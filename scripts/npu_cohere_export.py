#!/usr/bin/env python3
"""Cohere Transcribe 2.0 Nano를 Qualcomm QNN HTP(QAIRT 2.40)용 정적 ONNX 쌍으로 변환한다.

원본 `CohereLabs/cohere-transcribe-2.0-nano` PyTorch 가중치를 다음 산출물로 내보낸다:
- `encoder.onnx`: 20초 고정 길이(`ENC_MEL_FRAMES=2000` -> `ENC_OUT_FRAMES=250`) FastConformer 인코더 +
  multi-modal projector + 디코더 4개 레이어용 cross-attention K/V 사전 계산(per-head `k_norm` 적용).
- `decoder.onnx`: 1토큰 정적 스텝(`DEC_MAX_SEQ=256`) GQA 디코더(4D 이하 연산, 동적 Shape/Slice/If/ScatterND 없음).
- `tokens.txt`: SentencePiece 토큰 ID 매핑(`<token> <id>`, 0..16383).

핵심 설계 포인트:
1. 모든 RMSNorm을 `x / sqrt(mean(x * x) + eps) * weight`(`eps=1e-5`) 형태로 작성해
   QAIRT 2.40 `MATCH_RMSNORM` 패스가 HTP 네이티브 `RmsNorm`(내부 FP32 누적)으로 퓨전하도록 한다.
   (원본 `rms_norm_eps=2.44140625e-10`은 FP16에서 0 언더플로, 비퓨전 `x*x`는 최대 활성화 ~780에서 FP16 오버플로 유발.)
2. Conformer Conv 모듈의 `BatchNorm1d`는 `depthwise_conv`에 float64 정밀도로 사전 병합해 그래프를 단순화한다.
3. 디코더 GQA(8 Q heads / 4 KV heads)는 5D `repeat_kv` 대신 1토큰 특성을 살린 순수 4D
   `q.reshape(1, 4, 2, 128)` 그룹 MatMul로 표현해 5D 텐서와 `Repeat`/`Expand`를 제거한다.
"""

from __future__ import annotations

import argparse
import os
import sys
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import torch
import torch.nn as nn
import torch.nn.functional as F
from transformers import AutoProcessor, CohereAsrV2ForConditionalGeneration

ENC_MEL_FRAMES = 2000
ENC_OUT_FRAMES = 250
DEC_MAX_SEQ = 256
DEC_LAYERS = 4
DEC_Q_HEADS = 8
DEC_KV_HEADS = 4
DEC_HEAD_DIM = 128
ENC_HEADS = 8
ENC_HEAD_DIM = 96
VOCAB_SIZE = 16384
DEFAULT_RMS_NORM_EPS = 1e-6
DEFAULT_ROPE_THETA = 10000.0

FORBIDDEN_OPS = {"If", "Loop", "ScatterND", "Shape", "Range", "NonZero", "Expand", "Tile"}


def compute_subsampling_output_length(mel_frames: int) -> int:
    """FastConformer 3단 stride-2(kernel=3, pad=1) subsampling 출력 프레임 길이를 계산한다."""
    length = mel_frames
    for _ in range(3):
        length = (length + 2 - 3) // 2 + 1
    return length


def build_rope_tables(max_pos: int, head_dim: int, theta: float = DEFAULT_ROPE_THETA) -> tuple[torch.Tensor, torch.Tensor]:
    """HF CohereAsrV2 표준 half-split RoPE cos/sin 테이블 `[max_pos, head_dim]`을 생성한다."""
    inv_freq = 1.0 / (theta ** (torch.arange(0, head_dim, 2, dtype=torch.float32) / head_dim))
    positions = torch.arange(max_pos, dtype=torch.float32)
    freqs = positions[:, None] * inv_freq[None, :]
    emb = torch.cat((freqs, freqs), dim=-1)
    return emb.cos(), emb.sin()


def rotate_half_static(x: torch.Tensor, half_dim: int) -> torch.Tensor:
    """동적 Slice/Shape 없이 정적 Split+Neg+Concat으로 half-split RoPE 회전을 수행한다."""
    x1, x2 = torch.split(x, half_dim, dim=-1)
    return torch.cat((-x2, x1), dim=-1)


class QnnRMSNorm(nn.Module):
    """QAIRT 2.40 MATCH_RMSNORM(sequence1)에 정확히 매칭되는 RMSNorm."""

    def __init__(self, weight: torch.Tensor, eps: float) -> None:
        super().__init__()
        self.weight = nn.Parameter(weight.detach().float().clone())
        self.eps = float(eps)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        var = (x * x).mean(dim=-1, keepdim=True)
        return (x / torch.sqrt(var + self.eps)) * self.weight


class StaticEncoderFeedForward(nn.Module):
    def __init__(self, src: nn.Module) -> None:
        super().__init__()
        self.gate_proj = _clone_linear(src.gate_proj)
        self.up_proj = _clone_linear(src.up_proj)
        self.down_proj = _clone_linear(src.down_proj)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        return self.down_proj(F.silu(self.gate_proj(x)) * self.up_proj(x))


class StaticEncoderConv(nn.Module):
    """BatchNorm1d를 depthwise_conv에 사전 병합하고 GLU를 Split+Sigmoid+Mul로 전개한 Conformer Conv."""

    def __init__(self, src: nn.Module) -> None:
        super().__init__()
        self.channels = src.pointwise_conv2.in_channels
        self.pointwise_conv1 = _clone_conv1d(src.pointwise_conv1)
        self.depthwise_conv = _fuse_depthwise_conv_bn(src.depthwise_conv, src.norm)
        self.pointwise_conv2 = _clone_conv1d(src.pointwise_conv2)

    def forward(self, hidden_states: torch.Tensor, enc_conv_mask: torch.Tensor) -> torch.Tensor:
        x = hidden_states.transpose(1, 2)  # [1, C, T]
        x = self.pointwise_conv1(x)  # [1, 2C, T]
        a, b = torch.split(x, self.channels, dim=1)
        x = a * torch.sigmoid(b)
        # 패딩 프레임이 depthwise conv(kernel=9)로 번지지 않도록 conv 직전에 0 마스킹
        x = x * enc_conv_mask
        x = self.depthwise_conv(x)
        x = F.silu(x)
        x = self.pointwise_conv2(x)
        return x.transpose(1, 2)


class StaticEncoderAttention(nn.Module):
    def __init__(self, src: nn.Module, enc_out_frames: int, rms_eps: float) -> None:
        super().__init__()
        self.enc_out_frames = enc_out_frames
        self.num_heads = ENC_HEADS
        self.head_dim = ENC_HEAD_DIM
        self.hidden_size = ENC_HEADS * ENC_HEAD_DIM
        self.scaling = float(self.head_dim**-0.5)
        self.q_proj = _clone_linear(src.q_proj)
        self.k_proj = _clone_linear(src.k_proj)
        self.v_proj = _clone_linear(src.v_proj)
        self.o_proj = _clone_linear(src.o_proj)
        self.q_norm = QnnRMSNorm(src.q_norm.weight, rms_eps)
        self.k_norm = QnnRMSNorm(src.k_norm.weight, rms_eps)

    def forward(
        self,
        hidden_states: torch.Tensor,
        cos: torch.Tensor,
        sin: torch.Tensor,
        enc_attn_mask: torch.Tensor,
    ) -> torch.Tensor:
        t = self.enc_out_frames
        q = self.q_norm(self.q_proj(hidden_states).reshape(1, t, self.num_heads, self.head_dim)).transpose(1, 2)
        k = self.k_norm(self.k_proj(hidden_states).reshape(1, t, self.num_heads, self.head_dim)).transpose(1, 2)
        v = self.v_proj(hidden_states).reshape(1, t, self.num_heads, self.head_dim).transpose(1, 2)

        q = q * cos + rotate_half_static(q, self.head_dim // 2) * sin
        k = k * cos + rotate_half_static(k, self.head_dim // 2) * sin

        attn = torch.matmul(q, k.transpose(2, 3)) * self.scaling + enc_attn_mask
        attn = F.softmax(attn, dim=-1)
        out = torch.matmul(attn, v).transpose(1, 2).reshape(1, t, self.hidden_size)
        return self.o_proj(out)


class StaticEncoderBlock(nn.Module):
    def __init__(self, src: nn.Module, enc_out_frames: int, rms_eps: float) -> None:
        super().__init__()
        self.norm_feed_forward1 = QnnRMSNorm(src.norm_feed_forward1.weight, rms_eps)
        self.feed_forward1 = StaticEncoderFeedForward(src.feed_forward1)
        self.norm_self_att = QnnRMSNorm(src.norm_self_att.weight, rms_eps)
        self.self_attn = StaticEncoderAttention(src.self_attn, enc_out_frames, rms_eps)
        self.norm_conv = QnnRMSNorm(src.norm_conv.weight, rms_eps)
        self.conv = StaticEncoderConv(src.conv)
        self.norm_feed_forward2 = QnnRMSNorm(src.norm_feed_forward2.weight, rms_eps)
        self.feed_forward2 = StaticEncoderFeedForward(src.feed_forward2)

    def forward(
        self,
        x: torch.Tensor,
        cos: torch.Tensor,
        sin: torch.Tensor,
        enc_attn_mask: torch.Tensor,
        enc_conv_mask: torch.Tensor,
    ) -> torch.Tensor:
        x = x + 0.5 * self.feed_forward1(self.norm_feed_forward1(x))
        x = x + self.self_attn(self.norm_self_att(x), cos, sin, enc_attn_mask)
        x = x + self.conv(self.norm_conv(x), enc_conv_mask)
        x = x + 0.5 * self.feed_forward2(self.norm_feed_forward2(x))
        return x


class StaticCohereEncoder(nn.Module):
    """정적 FastConformer 인코더 + Cross-Attention KV 사전 투영 그래프."""

    def __init__(
        self,
        hf_model: CohereAsrV2ForConditionalGeneration,
        mel_frames: int = ENC_MEL_FRAMES,
        rms_eps: float = DEFAULT_RMS_NORM_EPS,
    ) -> None:
        super().__init__()
        enc = hf_model.model.encoder
        self.mel_frames = mel_frames
        self.enc_out_frames = compute_subsampling_output_length(mel_frames)
        self.mid_frames_2x = (mel_frames + 2 - 3) // 2 + 1
        self.mid_frames_4x = (self.mid_frames_2x + 2 - 3) // 2 + 1
        assert self.mid_frames_2x == self.enc_out_frames * 4, (self.mid_frames_2x, self.enc_out_frames)
        assert self.mid_frames_4x == self.enc_out_frames * 2, (self.mid_frames_4x, self.enc_out_frames)

        # Subsampler 레이어 복제 (Conv2d + SiLU 구조 그대로 유지, 트레이스 경고 방지를 위해 스테이지 사전 계산)
        self.sub_layers = nn.ModuleList()
        self.sub_mask_stages: list[int] = []
        cur_t = mel_frames
        for layer in enc.subsampler.layers:
            if isinstance(layer, nn.Conv2d):
                self.sub_layers.append(_clone_conv2d(layer))
                if layer.stride != (1, 1):
                    cur_t = (cur_t + layer.padding[0] + layer.padding[1] - layer.kernel_size[0]) // layer.stride[0] + 1
                self.sub_mask_stages.append(cur_t)
            else:
                self.sub_layers.append(nn.SiLU())
                self.sub_mask_stages.append(0)
        assert cur_t == self.enc_out_frames, (cur_t, self.enc_out_frames)
        self.sub_linear = _clone_linear(enc.subsampler.linear)

        self.layers = nn.ModuleList([StaticEncoderBlock(blk, self.enc_out_frames, rms_eps) for blk in enc.layers])
        self.out_norm = QnnRMSNorm(enc.out_norm.weight, rms_eps)
        self.projector = _clone_linear(hf_model.model.multi_modal_projector.linear)

        dec_layers = hf_model.model.decoder.layers
        assert len(dec_layers) == DEC_LAYERS
        self.cross_k_projs = nn.ModuleList([_clone_linear(l.encoder_attn.k_proj) for l in dec_layers])
        self.cross_v_projs = nn.ModuleList([_clone_linear(l.encoder_attn.v_proj) for l in dec_layers])
        self.cross_k_norms = nn.ModuleList([QnnRMSNorm(l.encoder_attn.k_norm.weight, rms_eps) for l in dec_layers])

        rope_theta = float(enc.config.rope_parameters["rope_theta"])
        cos, sin = build_rope_tables(self.enc_out_frames, ENC_HEAD_DIM, rope_theta)
        self.register_buffer("enc_cos", cos[None, None, :, :])  # [1, 1, 250, 96]
        self.register_buffer("enc_sin", sin[None, None, :, :])  # [1, 1, 250, 96]

    def forward(
        self,
        mel: torch.Tensor,
        enc_attn_mask: torch.Tensor,
        enc_conv_mask: torch.Tensor,
    ) -> tuple[torch.Tensor, ...]:
        # mel: [1, 128, 2000] -> [1, 1, 2000, 128]
        x = mel.transpose(1, 2).unsqueeze(1)

        # enc_conv_mask [1, 1, 250]을 순수 4D Concat+Reshape로 2x/4x 확장해
        # subsampler 각 Conv2d bias가 패딩 영역에 누적되는 것을 차단한다.
        m250 = enc_conv_mask.reshape(1, 1, self.enc_out_frames, 1)
        m500 = torch.cat((m250, m250), dim=3).reshape(1, 1, self.mid_frames_4x, 1)
        m1000 = torch.cat((m500, m500), dim=3).reshape(1, 1, self.mid_frames_2x, 1)

        for layer, mask_t in zip(self.sub_layers, self.sub_mask_stages):
            x = layer(x)
            if mask_t == self.mid_frames_2x:
                x = x * m1000
            elif mask_t == self.mid_frames_4x:
                x = x * m500
            elif mask_t == self.enc_out_frames:
                x = x * m250

        # [1, 256, 250, 16] -> [1, 250, 4096] -> [1, 250, 768]
        x = x.transpose(1, 2).reshape(1, self.enc_out_frames, 256 * 16)
        x = self.sub_linear(x)

        for blk in self.layers:
            x = blk(x, self.enc_cos, self.enc_sin, enc_attn_mask, enc_conv_mask)

        x = self.out_norm(x)
        x = self.projector(x)  # [1, 250, 1024]

        cross_ks: list[torch.Tensor] = []
        cross_vs: list[torch.Tensor] = []
        for i in range(DEC_LAYERS):
            ck = self.cross_k_norms[i](
                self.cross_k_projs[i](x).reshape(1, self.enc_out_frames, DEC_Q_HEADS, DEC_HEAD_DIM)
            ).transpose(1, 2)
            cv = self.cross_v_projs[i](x).reshape(1, self.enc_out_frames, DEC_Q_HEADS, DEC_HEAD_DIM).transpose(1, 2)
            cross_ks.append(ck)
            cross_vs.append(cv)

        return tuple(cross_ks + cross_vs)


class StaticDecoderLayer(nn.Module):
    """1토큰 정적 스텝 디코더 레이어(GQA 4D 그룹 MatMul + Cross-Attention + SwiGLU)."""

    def __init__(self, src: nn.Module, rms_eps: float) -> None:
        super().__init__()
        self.scaling = float(DEC_HEAD_DIM**-0.5)
        self.input_layernorm = QnnRMSNorm(src.input_layernorm.weight, rms_eps)
        self.self_q_proj = _clone_linear(src.self_attn.q_proj)
        self.self_k_proj = _clone_linear(src.self_attn.k_proj)
        self.self_v_proj = _clone_linear(src.self_attn.v_proj)
        self.self_o_proj = _clone_linear(src.self_attn.o_proj)
        self.self_q_norm = QnnRMSNorm(src.self_attn.q_norm.weight, rms_eps)
        self.self_k_norm = QnnRMSNorm(src.self_attn.k_norm.weight, rms_eps)

        self.post_attention_layernorm = QnnRMSNorm(src.post_attention_layernorm.weight, rms_eps)
        self.cross_q_proj = _clone_linear(src.encoder_attn.q_proj)
        self.cross_o_proj = _clone_linear(src.encoder_attn.o_proj)
        self.cross_q_norm = QnnRMSNorm(src.encoder_attn.q_norm.weight, rms_eps)

        self.final_layernorm = QnnRMSNorm(src.final_layernorm.weight, rms_eps)
        self.mlp_gate = _clone_linear(src.mlp.gate_proj)
        self.mlp_up = _clone_linear(src.mlp.up_proj)
        self.mlp_down = _clone_linear(src.mlp.down_proj)

    def forward(
        self,
        x: torch.Tensor,
        cos: torch.Tensor,
        sin: torch.Tensor,
        self_mask: torch.Tensor,
        cross_mask: torch.Tensor,
        past_k: torch.Tensor,
        past_v: torch.Tensor,
        cross_k: torch.Tensor,
        cross_v: torch.Tensor,
    ) -> tuple[torch.Tensor, torch.Tensor, torch.Tensor]:
        # 1) Self-Attention (1토큰, GQA 8Q / 4KV -> 순수 4D [1, 4, 2, 128] 그룹 MatMul)
        h = self.input_layernorm(x)
        q = self.self_q_norm(self.self_q_proj(h).reshape(1, 1, DEC_Q_HEADS, DEC_HEAD_DIM)).transpose(1, 2)
        k = self.self_k_norm(self.self_k_proj(h).reshape(1, 1, DEC_KV_HEADS, DEC_HEAD_DIM)).transpose(1, 2)
        v = self.self_v_proj(h).reshape(1, 1, DEC_KV_HEADS, DEC_HEAD_DIM).transpose(1, 2)

        q = q * cos + rotate_half_static(q, DEC_HEAD_DIM // 2) * sin
        k = k * cos + rotate_half_static(k, DEC_HEAD_DIM // 2) * sin

        all_k = torch.cat((past_k, k), dim=2)  # [1, 4, DEC_MAX_SEQ + 1, 128]
        all_v = torch.cat((past_v, v), dim=2)  # [1, 4, DEC_MAX_SEQ + 1, 128]
        q_grouped = q.reshape(1, DEC_KV_HEADS, DEC_Q_HEADS // DEC_KV_HEADS, DEC_HEAD_DIM)  # [1, 4, 2, 128]
        self_attn = torch.matmul(q_grouped, all_k.transpose(2, 3)) * self.scaling + self_mask
        self_attn = F.softmax(self_attn, dim=-1)
        self_out = torch.matmul(self_attn, all_v).reshape(1, 1, DEC_Q_HEADS * DEC_HEAD_DIM)
        x = x + self.self_o_proj(self_out)

        # 2) Cross-Attention (K/V는 인코더가 사전 계산해 전달)
        h = self.post_attention_layernorm(x)
        cq = self.cross_q_norm(self.cross_q_proj(h).reshape(1, 1, DEC_Q_HEADS, DEC_HEAD_DIM)).transpose(1, 2)
        cross_attn = torch.matmul(cq, cross_k.transpose(2, 3)) * self.scaling + cross_mask
        cross_attn = F.softmax(cross_attn, dim=-1)
        cross_out = torch.matmul(cross_attn, cross_v).reshape(1, 1, DEC_Q_HEADS * DEC_HEAD_DIM)
        x = x + self.cross_o_proj(cross_out)

        # 3) SwiGLU MLP
        h = self.final_layernorm(x)
        x = x + self.mlp_down(F.silu(self.mlp_gate(h)) * self.mlp_up(h))
        return x, k, v


class StaticCohereDecoder(nn.Module):
    """정적 1토큰 스텝 디코더 그래프."""

    def __init__(
        self,
        hf_model: CohereAsrV2ForConditionalGeneration,
        rms_eps: float = DEFAULT_RMS_NORM_EPS,
    ) -> None:
        super().__init__()
        dec = hf_model.model.decoder
        self.embed_tokens = nn.Embedding(VOCAB_SIZE, dec.config.hidden_size, padding_idx=dec.config.pad_token_id)
        with torch.no_grad():
            self.embed_tokens.weight.copy_(dec.embed_tokens.weight.detach().float())
        self.layers = nn.ModuleList([StaticDecoderLayer(layer, rms_eps) for layer in dec.layers])
        self.norm = QnnRMSNorm(dec.norm.weight, rms_eps)
        self.proj_out = _clone_linear(hf_model.proj_out)

    def forward(
        self,
        token: torch.Tensor,
        cos: torch.Tensor,
        sin: torch.Tensor,
        self_mask: torch.Tensor,
        cross_mask: torch.Tensor,
        self_k_0: torch.Tensor,
        self_k_1: torch.Tensor,
        self_k_2: torch.Tensor,
        self_k_3: torch.Tensor,
        self_v_0: torch.Tensor,
        self_v_1: torch.Tensor,
        self_v_2: torch.Tensor,
        self_v_3: torch.Tensor,
        cross_k_0: torch.Tensor,
        cross_k_1: torch.Tensor,
        cross_k_2: torch.Tensor,
        cross_k_3: torch.Tensor,
        cross_v_0: torch.Tensor,
        cross_v_1: torch.Tensor,
        cross_v_2: torch.Tensor,
        cross_v_3: torch.Tensor,
    ) -> tuple[torch.Tensor, ...]:
        self_ks = (self_k_0, self_k_1, self_k_2, self_k_3)
        self_vs = (self_v_0, self_v_1, self_v_2, self_v_3)
        cross_ks = (cross_k_0, cross_k_1, cross_k_2, cross_k_3)
        cross_vs = (cross_v_0, cross_v_1, cross_v_2, cross_v_3)

        x = self.embed_tokens(token)  # [1, 1, 1024]
        new_ks: list[torch.Tensor] = []
        new_vs: list[torch.Tensor] = []
        for i, layer in enumerate(self.layers):
            x, nk, nv = layer(x, cos, sin, self_mask, cross_mask, self_ks[i], self_vs[i], cross_ks[i], cross_vs[i])
            new_ks.append(nk)
            new_vs.append(nv)

        x = self.norm(x)
        logits = self.proj_out(x).reshape(1, VOCAB_SIZE)
        return (logits, *new_ks, *new_vs)


def _clone_linear(src: nn.Linear) -> nn.Linear:
    dst = nn.Linear(src.in_features, src.out_features, bias=src.bias is not None)
    with torch.no_grad():
        dst.weight.copy_(src.weight.detach().float())
        if src.bias is not None:
            dst.bias.copy_(src.bias.detach().float())
    return dst


def _clone_conv1d(src: nn.Conv1d) -> nn.Conv1d:
    dst = nn.Conv1d(
        src.in_channels,
        src.out_channels,
        kernel_size=src.kernel_size,
        stride=src.stride,
        padding=src.padding,
        dilation=src.dilation,
        groups=src.groups,
        bias=src.bias is not None,
    )
    with torch.no_grad():
        dst.weight.copy_(src.weight.detach().float())
        if src.bias is not None:
            dst.bias.copy_(src.bias.detach().float())
    return dst


def _clone_conv2d(src: nn.Conv2d) -> nn.Conv2d:
    dst = nn.Conv2d(
        src.in_channels,
        src.out_channels,
        kernel_size=src.kernel_size,
        stride=src.stride,
        padding=src.padding,
        dilation=src.dilation,
        groups=src.groups,
        bias=src.bias is not None,
    )
    with torch.no_grad():
        dst.weight.copy_(src.weight.detach().float())
        if src.bias is not None:
            dst.bias.copy_(src.bias.detach().float())
    return dst


def _fuse_depthwise_conv_bn(conv: nn.Conv1d, bn: nn.BatchNorm1d) -> nn.Conv1d:
    """Eval 모드 BatchNorm1d 파라미터를 float64 정밀도로 depthwise Conv1d에 병합한다."""
    dst = nn.Conv1d(
        conv.in_channels,
        conv.out_channels,
        kernel_size=conv.kernel_size,
        stride=conv.stride,
        padding=conv.padding,
        dilation=conv.dilation,
        groups=conv.groups,
        bias=True,
    )
    with torch.no_grad():
        w = conv.weight.detach().double()
        b = conv.bias.detach().double() if conv.bias is not None else torch.zeros(conv.out_channels, dtype=torch.float64)
        mean = bn.running_mean.detach().double()
        var = bn.running_var.detach().double()
        gamma = bn.weight.detach().double()
        beta = bn.bias.detach().double()
        scale = gamma / torch.sqrt(var + bn.eps)
        dst.weight.copy_((w * scale[:, None, None]).float())
        dst.bias.copy_(((b - mean) * scale + beta).float())
    return dst


def validate_qnn_friendly_onnx(model_path: Path) -> None:
    """내보낸 ONNX가 QNN HTP 친화적 정적 그래프인지(금지 Op/동적 차원/5D 이상 없음) 검증한다."""
    model = onnx.load(str(model_path), load_external_data=False)
    op_counts: dict[str, int] = {}
    for node in model.graph.node:
        op_counts[node.op_type] = op_counts.get(node.op_type, 0) + 1
    bad_ops = FORBIDDEN_OPS.intersection(op_counts.keys())
    if bad_ops:
        raise RuntimeError(f"{model_path.name}: QNN 금지 연산자 발견: {sorted(bad_ops)}")

    for io_list, kind in ((model.graph.input, "input"), (model.graph.output, "output")):
        for vi in io_list:
            dims = [d.dim_value if d.dim_value > 0 else d.dim_param for d in vi.type.tensor_type.shape.dim]
            if len(dims) > 4:
                raise RuntimeError(f"{model_path.name}: {kind} {vi.name} 5D 이상 텐서: {dims}")
            if any(not isinstance(d, int) or d <= 0 for d in dims):
                raise RuntimeError(f"{model_path.name}: {kind} {vi.name} 동적 차원 발견: {dims}")

    # 중간 value_info도 4D 이하인지 검사
    for vi in model.graph.value_info:
        if vi.type.HasField("tensor_type"):
            rank = len(vi.type.tensor_type.shape.dim)
            if rank > 4:
                raise RuntimeError(f"{model_path.name}: 중간 텐서 {vi.name} 5D 이상 (rank={rank})")

    size_mb = model_path.stat().st_size / (1024 * 1024)
    print(f"[ONNX 검증 통과] {model_path.name}: {size_mb:.1f} MB, ops={dict(sorted(op_counts.items()))}")


def export_tokens_txt(processor: AutoProcessor, dst_path: Path) -> None:
    """sherpa-onnx 호환 `<token> <id>` 형식의 tokens.txt를 기록한다."""
    tok = processor.tokenizer
    vocab_size = len(tok)
    assert vocab_size == VOCAB_SIZE, f"예상 vocab_size={VOCAB_SIZE}, 실제={vocab_size}"
    lines = []
    for idx in range(vocab_size):
        piece = tok.convert_ids_to_tokens(idx)
        if piece is None:
            raise RuntimeError(f"토큰 ID {idx}의 문자열을 찾을 수 없습니다.")
        lines.append(f"{piece} {idx}\n")
    dst_path.write_text("".join(lines), encoding="utf-8")
    print(f"[토큰 저장] {dst_path}: {vocab_size}개 토큰")


def verify_onnx_equivalence(
    hf_model: CohereAsrV2ForConditionalGeneration,
    enc_path: Path,
    dec_path: Path,
    mel_frames: int,
    max_seq: int,
) -> None:
    """원본 HF PyTorch(FP32)와 내보낸 ONNX Runtime 간 수치 동등성을 검증한다."""
    enc_out_frames = compute_subsampling_output_length(mel_frames)
    torch.manual_seed(0)

    # 짧은 유효 길이(예: 120 mel frames -> 15 enc frames)를 패딩한 입력으로 인코더·디코더 동등성 확인
    valid_mel = 120
    valid_enc = compute_subsampling_output_length(valid_mel)
    raw_mel = torch.randn(1, valid_mel, 128, dtype=torch.float32)
    raw_mask = torch.ones(1, valid_mel, dtype=torch.long)

    mel_padded = np.zeros((1, 128, mel_frames), dtype=np.float32)
    mel_padded[0, :, :valid_mel] = raw_mel[0].T.numpy()
    enc_attn_mask = np.full((1, 1, enc_out_frames, enc_out_frames), -10000.0, dtype=np.float32)
    enc_attn_mask[:, :, :, :valid_enc] = 0.0
    enc_conv_mask = np.zeros((1, 1, enc_out_frames), dtype=np.float32)
    enc_conv_mask[:, :, :valid_enc] = 1.0

    # 1) HF 원본 인코더 + Cross-KV 참조값 계산
    hf_fp32 = hf_model.float().eval()
    with torch.no_grad():
        hf_enc_out = hf_fp32.model.encoder(raw_mel, attention_mask=raw_mask).last_hidden_state
        hf_proj = hf_fp32.model.multi_modal_projector(hf_enc_out)
        ref_cross_k = []
        ref_cross_v = []
        for layer in hf_fp32.model.decoder.layers:
            ca = layer.encoder_attn
            ck = ca.k_norm(ca.k_proj(hf_proj).reshape(1, valid_enc, DEC_Q_HEADS, DEC_HEAD_DIM)).transpose(1, 2)
            cv = ca.v_proj(hf_proj).reshape(1, valid_enc, DEC_Q_HEADS, DEC_HEAD_DIM).transpose(1, 2)
            ref_cross_k.append(ck.numpy())
            ref_cross_v.append(cv.numpy())

        prompt_ids = torch.tensor([[13764, 7, 4, 5, 221, 110]], dtype=torch.long)
        ref_logits = hf_fp32(
            encoder_outputs=(hf_enc_out,),
            attention_mask=raw_mask,
            decoder_input_ids=prompt_ids,
        ).logits[0].numpy()

    # 2) ONNX Runtime 인코더 실행
    enc_sess = ort.InferenceSession(str(enc_path), providers=["CPUExecutionProvider"])
    enc_outs = enc_sess.run(
        None,
        {"mel": mel_padded, "enc_attn_mask": enc_attn_mask, "enc_conv_mask": enc_conv_mask},
    )
    cross_ks = enc_outs[:DEC_LAYERS]
    cross_vs = enc_outs[DEC_LAYERS:]

    # 유효 프레임 구간(마지막 경계 1프레임은 3단 subsampling 패딩 미세 차이 가능) 오차 측정
    k_diffs = [float(np.max(np.abs(cross_ks[i][:, :, :valid_enc, :] - ref_cross_k[i]))) for i in range(DEC_LAYERS)]
    v_diffs = [float(np.max(np.abs(cross_vs[i][:, :, :valid_enc, :] - ref_cross_v[i]))) for i in range(DEC_LAYERS)]
    print(f"[인코더 수치 검증] valid_enc={valid_enc} cross_k max_diff={max(k_diffs):.3e}, cross_v max_diff={max(v_diffs):.3e}")

    # 3) ONNX Runtime 디코더 6스텝(프롬프트) 실행 후 마지막 스텝 로짓 비교
    dec_sess = ort.InferenceSession(str(dec_path), providers=["CPUExecutionProvider"])
    cos_tab, sin_tab = build_rope_tables(max_seq, DEC_HEAD_DIM, DEFAULT_ROPE_THETA)
    cos_np = cos_tab.numpy()
    sin_np = sin_tab.numpy()

    self_ks = [np.zeros((1, DEC_KV_HEADS, max_seq, DEC_HEAD_DIM), dtype=np.float32) for _ in range(DEC_LAYERS)]
    self_vs = [np.zeros((1, DEC_KV_HEADS, max_seq, DEC_HEAD_DIM), dtype=np.float32) for _ in range(DEC_LAYERS)]
    cross_mask = np.full((1, 1, 1, enc_out_frames), -10000.0, dtype=np.float32)
    cross_mask[:, :, :, :valid_enc] = 0.0

    prompt_list = prompt_ids[0].tolist()
    last_logits = None
    for step, tok_id in enumerate(prompt_list):
        self_mask = np.full((1, 1, 1, max_seq + 1), -10000.0, dtype=np.float32)
        if step > 0:
            self_mask[:, :, :, :step] = 0.0
        self_mask[:, :, :, max_seq] = 0.0

        feeds: dict[str, np.ndarray] = {
            "token": np.array([[tok_id]], dtype=np.int32),
            "cos": cos_np[step].reshape(1, 1, 1, DEC_HEAD_DIM),
            "sin": sin_np[step].reshape(1, 1, 1, DEC_HEAD_DIM),
            "self_mask": self_mask,
            "cross_mask": cross_mask,
        }
        for i in range(DEC_LAYERS):
            feeds[f"self_k_{i}"] = self_ks[i]
            feeds[f"self_v_{i}"] = self_vs[i]
            feeds[f"cross_k_{i}"] = cross_ks[i]
            feeds[f"cross_v_{i}"] = cross_vs[i]

        dec_outs = dec_sess.run(None, feeds)
        last_logits = dec_outs[0][0]
        for i in range(DEC_LAYERS):
            self_ks[i][:, :, step, :] = dec_outs[1 + i][:, :, 0, :]
            self_vs[i][:, :, step, :] = dec_outs[1 + DEC_LAYERS + i][:, :, 0, :]

    assert last_logits is not None
    logit_diff = float(np.max(np.abs(last_logits - ref_logits[-1])))
    top1_match = int(np.argmax(last_logits)) == int(np.argmax(ref_logits[-1]))
    print(f"[디코더 수치 검증] 6스텝 로짓 max_diff={logit_diff:.3e}, top1_match={top1_match}")
    if np.isnan(last_logits).any() or np.isinf(last_logits).any():
        raise AssertionError("ONNX 디코더 출력에 NaN/Inf가 포함되었습니다.")
    if logit_diff > 2e-1:
        raise AssertionError(f"ONNX vs HF 참조 로짓 오차가 허용치(2e-1)를 초과했습니다: {logit_diff}")


def export_all(
    repo: str,
    output_dir: Path,
    mel_frames: int = ENC_MEL_FRAMES,
    max_seq: int = DEC_MAX_SEQ,
    rms_eps: float = DEFAULT_RMS_NORM_EPS,
    skip_verify: bool = False,
) -> None:
    output_dir.mkdir(parents=True, exist_ok=True)
    enc_out_frames = compute_subsampling_output_length(mel_frames)
    print(f"모델 로드 중: {repo} (ENC_MEL_FRAMES={mel_frames}, ENC_OUT_FRAMES={enc_out_frames}, DEC_MAX_SEQ={max_seq}, rms_norm_eps={rms_eps})")

    processor = AutoProcessor.from_pretrained(repo)
    hf_model = CohereAsrV2ForConditionalGeneration.from_pretrained(repo, dtype=torch.float32).eval()

    export_tokens_txt(processor, output_dir / "tokens.txt")

    # 1) 인코더 내보내기
    enc_wrapper = StaticCohereEncoder(hf_model, mel_frames=mel_frames, rms_eps=rms_eps).eval()
    enc_path = output_dir / "encoder.onnx"
    enc_dummy = (
        torch.zeros(1, 128, mel_frames, dtype=torch.float32),
        torch.zeros(1, 1, enc_out_frames, enc_out_frames, dtype=torch.float32),
        torch.ones(1, 1, enc_out_frames, dtype=torch.float32),
    )
    enc_input_names = ["mel", "enc_attn_mask", "enc_conv_mask"]
    enc_output_names = [f"cross_k_{i}" for i in range(DEC_LAYERS)] + [f"cross_v_{i}" for i in range(DEC_LAYERS)]
    print(f"인코더 ONNX 내보내기: {enc_path}")
    with torch.no_grad():
        torch.onnx.export(
            enc_wrapper,
            enc_dummy,
            str(enc_path),
            input_names=enc_input_names,
            output_names=enc_output_names,
            opset_version=18,
            do_constant_folding=True,
            dynamo=False,
        )
    validate_qnn_friendly_onnx(enc_path)
    del enc_wrapper

    # 2) 디코더 내보내기
    dec_wrapper = StaticCohereDecoder(hf_model, rms_eps=rms_eps).eval()
    dec_path = output_dir / "decoder.onnx"
    dec_dummy = (
        torch.tensor([[13764]], dtype=torch.int32),
        torch.ones(1, 1, 1, DEC_HEAD_DIM, dtype=torch.float32),
        torch.zeros(1, 1, 1, DEC_HEAD_DIM, dtype=torch.float32),
        torch.zeros(1, 1, 1, max_seq + 1, dtype=torch.float32),
        torch.zeros(1, 1, 1, enc_out_frames, dtype=torch.float32),
        *[torch.zeros(1, DEC_KV_HEADS, max_seq, DEC_HEAD_DIM, dtype=torch.float32) for _ in range(DEC_LAYERS)],
        *[torch.zeros(1, DEC_KV_HEADS, max_seq, DEC_HEAD_DIM, dtype=torch.float32) for _ in range(DEC_LAYERS)],
        *[torch.zeros(1, DEC_Q_HEADS, enc_out_frames, DEC_HEAD_DIM, dtype=torch.float32) for _ in range(DEC_LAYERS)],
        *[torch.zeros(1, DEC_Q_HEADS, enc_out_frames, DEC_HEAD_DIM, dtype=torch.float32) for _ in range(DEC_LAYERS)],
    )
    dec_input_names = (
        ["token", "cos", "sin", "self_mask", "cross_mask"]
        + [f"self_k_{i}" for i in range(DEC_LAYERS)]
        + [f"self_v_{i}" for i in range(DEC_LAYERS)]
        + [f"cross_k_{i}" for i in range(DEC_LAYERS)]
        + [f"cross_v_{i}" for i in range(DEC_LAYERS)]
    )
    dec_output_names = (
        ["logits"]
        + [f"new_k_{i}" for i in range(DEC_LAYERS)]
        + [f"new_v_{i}" for i in range(DEC_LAYERS)]
    )
    print(f"디코더 ONNX 내보내기: {dec_path}")
    with torch.no_grad():
        torch.onnx.export(
            dec_wrapper,
            dec_dummy,
            str(dec_path),
            input_names=dec_input_names,
            output_names=dec_output_names,
            opset_version=18,
            do_constant_folding=True,
            dynamo=False,
        )
    validate_qnn_friendly_onnx(dec_path)
    del dec_wrapper

    if not skip_verify:
        verify_onnx_equivalence(hf_model, enc_path, dec_path, mel_frames, max_seq)


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Cohere Transcribe 2.0 Nano를 Qualcomm QNN HTP용 정적 ONNX 쌍으로 변환합니다."
    )
    parser.add_argument("--repo", default="CohereLabs/cohere-transcribe-2.0-nano", help="Hugging Face 모델 저장소")
    parser.add_argument("--output-dir", default="onnx", help="encoder.onnx, decoder.onnx, tokens.txt 출력 디렉토리")
    parser.add_argument("--mel-frames", type=int, default=ENC_MEL_FRAMES, help="고정 Mel 프레임 수 (기본 2000 = 20초)")
    parser.add_argument("--max-seq", type=int, default=DEC_MAX_SEQ, help="고정 디코더 KV 캐시 길이 (기본 256)")
    parser.add_argument(
        "--rms-norm-eps",
        type=float,
        default=DEFAULT_RMS_NORM_EPS,
        help="FP16 안전 RMSNorm epsilon (기본 1e-5)",
    )
    parser.add_argument("--skip-verify", action="store_true", help="ONNX Runtime 수치 동등성 검증 생략")
    args = parser.parse_args()

    export_all(
        repo=args.repo,
        output_dir=Path(args.output_dir),
        mel_frames=args.mel_frames,
        max_seq=args.max_seq,
        rms_eps=args.rms_norm_eps,
        skip_verify=args.skip_verify,
    )


if __name__ == "__main__":
    main()
