#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "HTP/QnnHtpDevice.h"
#include "HTP/QnnHtpMem.h"
#include "HTP/QnnHtpPerfInfrastructure.h"
#include "QnnInterface.h"
#include "System/QnnSystemInterface.h"

#define TAG "CohereQnn"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

#define ENC_MEL_CHANNELS 128u
#define ENC_MEL_FRAMES 2000u
#define ENC_OUT_FRAMES 250u
#define DEC_LAYERS 4u
#define DEC_Q_HEADS 8u
#define DEC_KV_HEADS 4u
#define DEC_HEAD_DIM 128u
#define DEC_MAX_SEQ 256u
#define DEC_SELF_MASK_LEN (DEC_MAX_SEQ + 1u)
#define VOCAB_SIZE 16384u

#define EXPECTED_MEL_ELEMS (ENC_MEL_CHANNELS * ENC_MEL_FRAMES)
#define EXPECTED_ENC_ATTN_ELEMS (ENC_OUT_FRAMES * ENC_OUT_FRAMES)
#define EXPECTED_ENC_CONV_ELEMS ENC_OUT_FRAMES
#define EXPECTED_CROSS_ELEMS (DEC_Q_HEADS * ENC_OUT_FRAMES * DEC_HEAD_DIM)
#define EXPECTED_SELF_ELEMS (DEC_KV_HEADS * DEC_MAX_SEQ * DEC_HEAD_DIM)
#define EXPECTED_NEW_KV_ELEMS (DEC_KV_HEADS * DEC_HEAD_DIM)

#define MASK_NEG_INF (-10000.0f)
#define ROPE_THETA 10000.0

typedef Qnn_ErrorHandle_t (*QnnGetProvidersFn)(const QnnInterface_t***, uint32_t*);
typedef Qnn_ErrorHandle_t (*QnnSysGetProvidersFn)(const QnnSystemInterface_t***, uint32_t*);
typedef void* (*RpcMemAllocFn)(int, uint32_t, int);
typedef int (*RpcMemToFdFn)(void*);
typedef void (*RpcMemFreeFn)(void*);

typedef struct {
    Qnn_ContextHandle_t context;
    Qnn_GraphHandle_t graph;
    char* graph_name;

    uint32_t num_in;
    uint32_t num_out;
    Qnn_Tensor_t* in_tensors;
    Qnn_Tensor_t* out_tensors;
    Qnn_Tensor_t* exec_in;
    Qnn_Tensor_t* exec_out;

    void** host_bufs;
    size_t* buf_bytes;
    Qnn_DataType_t* dtypes;
    Qnn_MemHandle_t* mem_handles;

    bool use_shared;
    void* rpc_block;
} QnnGraphState;

typedef struct {
    pthread_mutex_t lock;
    void* htp_lib;
    void* sys_lib;
    void* rpc_lib;
    RpcMemAllocFn rpc_alloc;
    RpcMemToFdFn rpc_to_fd;
    RpcMemFreeFn rpc_free;

    QNN_INTERFACE_VER_TYPE qnn;
    bool has_qnn;
    Qnn_LogHandle_t log_handle;
    Qnn_BackendHandle_t backend;
    Qnn_DeviceHandle_t device;

    QnnHtpDevice_PerfInfrastructure_t* htp_perf_infra;
    uint32_t power_config_id;
    bool has_power_config;
    bool perf_is_burst;

    QnnGraphState enc;
    QnnGraphState dec;

    // 인코더 텐서 슬롯 인덱스 (입력: 0..num_in-1, 출력: num_in..num_in+num_out-1)
    int e_mel;
    int e_attn_mask;
    int e_conv_mask;
    int e_cross_k[DEC_LAYERS];
    int e_cross_v[DEC_LAYERS];

    // 디코더 텐서 슬롯 인덱스
    int d_token;
    int d_cos;
    int d_sin;
    int d_self_mask;
    int d_cross_mask;
    int d_self_k[DEC_LAYERS];
    int d_self_v[DEC_LAYERS];
    int d_cross_k[DEC_LAYERS];
    int d_cross_v[DEC_LAYERS];
    int d_logits;
    int d_new_k[DEC_LAYERS];
    int d_new_v[DEC_LAYERS];

    // 사전 계산된 디코더 RoPE cos/sin 테이블 [DEC_MAX_SEQ][DEC_HEAD_DIM]
    float rope_cos[DEC_MAX_SEQ][DEC_HEAD_DIM];
    float rope_sin[DEC_MAX_SEQ][DEC_HEAD_DIM];
} CohereQnnSession;

static int64_t now_us(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000LL + (int64_t)ts.tv_nsec / 1000LL;
}

static void qnn_log_callback(const char* fmt, QnnLog_Level_t level, uint64_t timestamp, va_list args) {
    (void)timestamp;
    int prio = ANDROID_LOG_INFO;
    if (level == QNN_LOG_LEVEL_ERROR) prio = ANDROID_LOG_ERROR;
    else if (level == QNN_LOG_LEVEL_WARN) prio = ANDROID_LOG_WARN;
    else if (level >= QNN_LOG_LEVEL_DEBUG) prio = ANDROID_LOG_DEBUG;
    __android_log_vprint(prio, "CohereQnnNative", fmt ? fmt : "", args);
}

static const QnnSystemContext_GraphInfo_t* extract_graphs(
    const QnnSystemContext_BinaryInfo_t* info, uint32_t* count) {
    if (!info) return NULL;
    if (info->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_1) {
        *count = info->contextBinaryInfoV1.numGraphs;
        return info->contextBinaryInfoV1.graphs;
    } else if (info->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_2) {
        *count = info->contextBinaryInfoV2.numGraphs;
        return info->contextBinaryInfoV2.graphs;
    } else if (info->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_3) {
        *count = info->contextBinaryInfoV3.numGraphs;
        return info->contextBinaryInfoV3.graphs;
    }
    return NULL;
}

static int parse_graph_info(
    const QnnSystemContext_GraphInfo_t* gi, const char** name,
    uint32_t* nin, Qnn_Tensor_t** ins,
    uint32_t* nout, Qnn_Tensor_t** outs) {
    if (gi->version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_1) {
        *name = gi->graphInfoV1.graphName;
        *nin = gi->graphInfoV1.numGraphInputs;
        *ins = gi->graphInfoV1.graphInputs;
        *nout = gi->graphInfoV1.numGraphOutputs;
        *outs = gi->graphInfoV1.graphOutputs;
        return 0;
    } else if (gi->version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_2) {
        *name = gi->graphInfoV2.graphName;
        *nin = gi->graphInfoV2.numGraphInputs;
        *ins = gi->graphInfoV2.graphInputs;
        *nout = gi->graphInfoV2.numGraphOutputs;
        *outs = gi->graphInfoV2.graphOutputs;
        return 0;
    } else if (gi->version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_3) {
        *name = gi->graphInfoV3.graphName;
        *nin = gi->graphInfoV3.numGraphInputs;
        *ins = gi->graphInfoV3.graphInputs;
        *nout = gi->graphInfoV3.numGraphOutputs;
        *outs = gi->graphInfoV3.graphOutputs;
        return 0;
    }
    return -1;
}

static const char* tensor_name(const Qnn_Tensor_t* t) {
    return (t->version == QNN_TENSOR_VERSION_2) ? t->v2.name : t->v1.name;
}

static uint32_t tensor_rank(const Qnn_Tensor_t* t) {
    return (t->version == QNN_TENSOR_VERSION_2) ? t->v2.rank : t->v1.rank;
}

static uint32_t* tensor_dims(const Qnn_Tensor_t* t) {
    return (t->version == QNN_TENSOR_VERSION_2) ? t->v2.dimensions : t->v1.dimensions;
}

static Qnn_DataType_t tensor_dtype(const Qnn_Tensor_t* t) {
    return (t->version == QNN_TENSOR_VERSION_2) ? t->v2.dataType : t->v1.dataType;
}

static size_t tensor_elems(const Qnn_Tensor_t* t) {
    uint32_t rank = tensor_rank(t);
    uint32_t* dims = tensor_dims(t);
    if (rank == 0 || !dims) return 0;
    size_t elems = 1;
    for (uint32_t i = 0; i < rank; ++i) elems *= dims[i];
    return elems;
}

static size_t dtype_bpe(Qnn_DataType_t dt) {
    switch (dt) {
        case QNN_DATATYPE_FLOAT_16: return sizeof(uint16_t);
        case QNN_DATATYPE_FLOAT_32: return sizeof(float);
        case QNN_DATATYPE_INT_32: return sizeof(int32_t);
        case QNN_DATATYPE_INT_64: return sizeof(int64_t);
        default: return 0;
    }
}

static uint16_t f32_to_f16(float x) {
    uint32_t bits;
    memcpy(&bits, &x, sizeof(bits));
    uint32_t sign = (bits >> 16) & 0x8000u;
    int32_t exp = (int32_t)((bits >> 23) & 0xFFu) - 127 + 15;
    uint32_t mant = bits & 0x7FFFFFu;
    if (exp <= 0) {
        if (exp < -10) return (uint16_t)sign;
        mant |= 0x800000u;
        uint32_t shift = (uint32_t)(14 - exp);
        return (uint16_t)(sign | (mant >> shift));
    }
    if (exp >= 31) return (uint16_t)(sign | 0x7C00u);
    uint32_t rounded = (mant + 0x1000u) >> 13;
    if (rounded >= 0x400u) {
        rounded = 0;
        exp += 1;
        if (exp >= 31) return (uint16_t)(sign | 0x7C00u);
    }
    return (uint16_t)(sign | ((uint32_t)exp << 10) | (rounded & 0x3FFu));
}

static float f16_to_f32(uint16_t h) {
    uint32_t sign = (uint32_t)(h & 0x8000u) << 16;
    uint32_t exp = (h >> 10) & 0x1Fu;
    uint32_t mant = h & 0x3FFu;
    uint32_t bits;
    if (exp == 0) {
        if (mant == 0) {
            bits = sign;
        } else {
            uint32_t e = 127 - 15 + 1;
            while ((mant & 0x400u) == 0) {
                mant <<= 1;
                e--;
            }
            mant &= 0x3FFu;
            bits = sign | (e << 23) | (mant << 13);
        }
    } else if (exp == 31) {
        bits = sign | 0x7F800000u | (mant << 13);
    } else {
        bits = sign | ((exp - 15 + 127) << 23) | (mant << 13);
    }
    float out;
    memcpy(&out, &bits, sizeof(out));
    return out;
}

static bool deep_copy_tensor(const Qnn_Tensor_t* src, Qnn_Tensor_t* dst) {
    memset(dst, 0, sizeof(*dst));
    dst->version = src->version;
    if (src->version == QNN_TENSOR_VERSION_1) {
        dst->v1 = src->v1;
        dst->v1.name = strdup(src->v1.name ? src->v1.name : "");
        if (!dst->v1.name) return false;
        if (src->v1.rank > 0 && src->v1.dimensions) {
            dst->v1.dimensions = (uint32_t*)calloc(src->v1.rank, sizeof(uint32_t));
            if (!dst->v1.dimensions) return false;
            memcpy(dst->v1.dimensions, src->v1.dimensions, src->v1.rank * sizeof(uint32_t));
        } else {
            dst->v1.dimensions = NULL;
        }
        dst->v1.memType = QNN_TENSORMEMTYPE_RAW;
        dst->v1.clientBuf.data = NULL;
        dst->v1.clientBuf.dataSize = 0;
        return true;
    } else if (src->version == QNN_TENSOR_VERSION_2) {
        dst->v2 = src->v2;
        dst->v2.name = strdup(src->v2.name ? src->v2.name : "");
        if (!dst->v2.name) return false;
        if (src->v2.rank > 0 && src->v2.dimensions) {
            dst->v2.dimensions = (uint32_t*)calloc(src->v2.rank, sizeof(uint32_t));
            if (!dst->v2.dimensions) return false;
            memcpy(dst->v2.dimensions, src->v2.dimensions, src->v2.rank * sizeof(uint32_t));
        } else {
            dst->v2.dimensions = NULL;
        }
        if (src->v2.rank > 0 && src->v2.isDynamicDimensions) {
            dst->v2.isDynamicDimensions = (uint8_t*)calloc(src->v2.rank, sizeof(uint8_t));
            if (!dst->v2.isDynamicDimensions) return false;
            memcpy(dst->v2.isDynamicDimensions, src->v2.isDynamicDimensions, src->v2.rank * sizeof(uint8_t));
        } else {
            dst->v2.isDynamicDimensions = NULL;
        }
        dst->v2.memType = QNN_TENSORMEMTYPE_RAW;
        dst->v2.clientBuf.data = NULL;
        dst->v2.clientBuf.dataSize = 0;
        return true;
    }
    return false;
}

static void free_copied_tensor(Qnn_Tensor_t* t) {
    if (t->version == QNN_TENSOR_VERSION_1) {
        free((void*)t->v1.name);
        free(t->v1.dimensions);
        t->v1.name = NULL;
        t->v1.dimensions = NULL;
    } else if (t->version == QNN_TENSOR_VERSION_2) {
        free((void*)t->v2.name);
        free(t->v2.dimensions);
        free(t->v2.isDynamicDimensions);
        t->v2.name = NULL;
        t->v2.dimensions = NULL;
        t->v2.isDynamicDimensions = NULL;
    }
}

static void bind_exec_slot(const QnnGraphState* g, Qnn_Tensor_t* dst, uint32_t slot) {
    if (dst->version == QNN_TENSOR_VERSION_2) {
        if (g->use_shared) {
            dst->v2.memType = QNN_TENSORMEMTYPE_MEMHANDLE;
            dst->v2.memHandle = g->mem_handles[slot];
        } else {
            dst->v2.memType = QNN_TENSORMEMTYPE_RAW;
            dst->v2.clientBuf.data = g->host_bufs[slot];
            dst->v2.clientBuf.dataSize = (uint32_t)g->buf_bytes[slot];
        }
    } else {
        if (g->use_shared) {
            dst->v1.memType = QNN_TENSORMEMTYPE_MEMHANDLE;
            dst->v1.memHandle = g->mem_handles[slot];
        } else {
            dst->v1.memType = QNN_TENSORMEMTYPE_RAW;
            dst->v1.clientBuf.data = g->host_bufs[slot];
            dst->v1.clientBuf.dataSize = (uint32_t)g->buf_bytes[slot];
        }
    }
}

static void prepare_graph_exec(QnnGraphState* g) {
    for (uint32_t i = 0; i < g->num_in; ++i) {
        g->exec_in[i] = g->in_tensors[i];
        bind_exec_slot(g, &g->exec_in[i], i);
    }
    for (uint32_t i = 0; i < g->num_out; ++i) {
        g->exec_out[i] = g->out_tensors[i];
        bind_exec_slot(g, &g->exec_out[i], g->num_in + i);
    }
}

static void deregister_graph_shared(CohereQnnSession* s, QnnGraphState* g) {
    if (!g->use_shared) return;
    uint32_t total = g->num_in + g->num_out;
    if (s->has_qnn && s->qnn.memDeRegister && g->mem_handles) {
        Qnn_MemHandle_t* handles = (Qnn_MemHandle_t*)calloc(total, sizeof(Qnn_MemHandle_t));
        if (handles) {
            uint32_t nh = 0;
            for (uint32_t i = 0; i < total; ++i) {
                if (g->mem_handles[i]) handles[nh++] = g->mem_handles[i];
                g->mem_handles[i] = NULL;
            }
            if (nh > 0) s->qnn.memDeRegister(handles, nh);
            free(handles);
        }
    }
    g->use_shared = false;
}

static bool fallback_graph_to_raw(CohereQnnSession* s, QnnGraphState* g) {
    uint32_t total = g->num_in + g->num_out;
    void** heap_bufs = (void**)calloc(total, sizeof(void*));
    if (!heap_bufs) return false;
    for (uint32_t i = 0; i < total; ++i) {
        heap_bufs[i] = calloc(1, g->buf_bytes[i]);
        if (!heap_bufs[i]) {
            for (uint32_t j = 0; j < i; ++j) free(heap_bufs[j]);
            free(heap_bufs);
            return false;
        }
        if (g->host_bufs[i]) memcpy(heap_bufs[i], g->host_bufs[i], g->buf_bytes[i]);
    }
    deregister_graph_shared(s, g);
    if (g->rpc_block && s->rpc_free) {
        s->rpc_free(g->rpc_block);
        g->rpc_block = NULL;
    }
    for (uint32_t i = 0; i < total; ++i) g->host_bufs[i] = heap_bufs[i];
    free(heap_bufs);
    prepare_graph_exec(g);
    LOGW("graph %s fell back to copy buffers", g->graph_name ? g->graph_name : "?");
    return true;
}

static void destroy_graph(CohereQnnSession* s, QnnGraphState* g) {
    bool was_shared = g->use_shared;
    deregister_graph_shared(s, g);
    if (g->rpc_block && s->rpc_free) {
        s->rpc_free(g->rpc_block);
        g->rpc_block = NULL;
    }
    if (g->host_bufs) {
        if (!was_shared) {
            uint32_t total = g->num_in + g->num_out;
            for (uint32_t i = 0; i < total; ++i) free(g->host_bufs[i]);
        }
        free(g->host_bufs);
        g->host_bufs = NULL;
    }
    free(g->buf_bytes); g->buf_bytes = NULL;
    free(g->dtypes); g->dtypes = NULL;
    free(g->mem_handles); g->mem_handles = NULL;
    free(g->exec_in); g->exec_in = NULL;
    free(g->exec_out); g->exec_out = NULL;
    if (g->in_tensors) {
        for (uint32_t i = 0; i < g->num_in; ++i) free_copied_tensor(&g->in_tensors[i]);
        free(g->in_tensors);
        g->in_tensors = NULL;
    }
    if (g->out_tensors) {
        for (uint32_t i = 0; i < g->num_out; ++i) free_copied_tensor(&g->out_tensors[i]);
        free(g->out_tensors);
        g->out_tensors = NULL;
    }
    free(g->graph_name); g->graph_name = NULL;
    if (s->has_qnn && g->context && s->qnn.contextFree) {
        s->qnn.contextFree(g->context, NULL);
        g->context = NULL;
    }
    g->graph = NULL;
    g->num_in = g->num_out = 0;
}

static bool load_graph_from_file(
    CohereQnnSession* s,
    const QNN_SYSTEM_INTERFACE_VER_TYPE* sys,
    const char* path,
    QnnGraphState* g) {
    FILE* fp = fopen(path, "rb");
    if (!fp) {
        LOGE("cannot open context binary: %s", path);
        return false;
    }
    if (fseek(fp, 0, SEEK_END) != 0) {
        fclose(fp);
        return false;
    }
    long fsz = ftell(fp);
    if (fsz <= 0) {
        fclose(fp);
        return false;
    }
    rewind(fp);
    void* bin_buf = malloc((size_t)fsz);
    if (!bin_buf) {
        fclose(fp);
        return false;
    }
    if (fread(bin_buf, 1, (size_t)fsz, fp) != (size_t)fsz) {
        free(bin_buf);
        fclose(fp);
        return false;
    }
    fclose(fp);

    QnnSystemContext_Handle_t sys_ctx = NULL;
    if (!sys->systemContextCreate || sys->systemContextCreate(&sys_ctx) != QNN_SUCCESS) {
        free(bin_buf);
        return false;
    }
    const QnnSystemContext_BinaryInfo_t* binfo = NULL;
    Qnn_ContextBinarySize_t binfo_sz = 0;
    if (sys->systemContextGetBinaryInfo(sys_ctx, bin_buf, (uint64_t)fsz, &binfo, &binfo_sz) != QNN_SUCCESS) {
        sys->systemContextFree(sys_ctx);
        free(bin_buf);
        LOGE("systemContextGetBinaryInfo failed: %s", path);
        return false;
    }
    uint32_t ngraphs = 0;
    const QnnSystemContext_GraphInfo_t* graphs = extract_graphs(binfo, &ngraphs);
    if (!graphs || ngraphs == 0) {
        sys->systemContextFree(sys_ctx);
        free(bin_buf);
        return false;
    }

    const char* gname = NULL;
    Qnn_Tensor_t* ins = NULL;
    Qnn_Tensor_t* outs = NULL;
    if (parse_graph_info(&graphs[0], &gname, &g->num_in, &ins, &g->num_out, &outs) != 0) {
        sys->systemContextFree(sys_ctx);
        free(bin_buf);
        return false;
    }
    g->graph_name = strdup(gname ? gname : "");
    g->in_tensors = (Qnn_Tensor_t*)calloc(g->num_in, sizeof(Qnn_Tensor_t));
    g->out_tensors = (Qnn_Tensor_t*)calloc(g->num_out, sizeof(Qnn_Tensor_t));
    g->exec_in = (Qnn_Tensor_t*)calloc(g->num_in, sizeof(Qnn_Tensor_t));
    g->exec_out = (Qnn_Tensor_t*)calloc(g->num_out, sizeof(Qnn_Tensor_t));
    if (!g->graph_name || !g->in_tensors || !g->out_tensors || !g->exec_in || !g->exec_out) {
        sys->systemContextFree(sys_ctx);
        free(bin_buf);
        return false;
    }
    for (uint32_t i = 0; i < g->num_in; ++i) {
        if (!deep_copy_tensor(&ins[i], &g->in_tensors[i])) {
            sys->systemContextFree(sys_ctx);
            free(bin_buf);
            return false;
        }
    }
    for (uint32_t i = 0; i < g->num_out; ++i) {
        if (!deep_copy_tensor(&outs[i], &g->out_tensors[i])) {
            sys->systemContextFree(sys_ctx);
            free(bin_buf);
            return false;
        }
    }
    sys->systemContextFree(sys_ctx);

    Qnn_ErrorHandle_t crc = s->qnn.contextCreateFromBinary(
        s->backend, s->device, NULL, bin_buf, (Qnn_ContextBinarySize_t)fsz, &g->context, NULL);
    free(bin_buf);
    if (crc != QNN_SUCCESS) {
        LOGE("contextCreateFromBinary failed for %s: %lu", path, (unsigned long)crc);
        return false;
    }
    if (s->qnn.graphRetrieve(g->context, g->graph_name, &g->graph) != QNN_SUCCESS) {
        LOGE("graphRetrieve failed for %s", g->graph_name);
        return false;
    }

    uint32_t total = g->num_in + g->num_out;
    g->host_bufs = (void**)calloc(total, sizeof(void*));
    g->buf_bytes = (size_t*)calloc(total, sizeof(size_t));
    g->dtypes = (Qnn_DataType_t*)calloc(total, sizeof(Qnn_DataType_t));
    g->mem_handles = (Qnn_MemHandle_t*)calloc(total, sizeof(Qnn_MemHandle_t));
    if (!g->host_bufs || !g->buf_bytes || !g->dtypes || !g->mem_handles) return false;

    for (uint32_t i = 0; i < total; ++i) {
        const Qnn_Tensor_t* t = (i < g->num_in) ? &g->in_tensors[i] : &g->out_tensors[i - g->num_in];
        Qnn_DataType_t dt = tensor_dtype(t);
        size_t bpe = dtype_bpe(dt);
        size_t elems = tensor_elems(t);
        if (bpe == 0 || elems == 0) {
            LOGE("unsupported tensor %s dtype=%d elems=%zu", tensor_name(t), (int)dt, elems);
            return false;
        }
        g->dtypes[i] = dt;
        g->buf_bytes[i] = elems * bpe;
    }

    // rpcmem zero-copy 공유 버퍼 시도 (실패 시 힙 버퍼로 자동 폴백)
    if (s->rpc_alloc && s->rpc_to_fd && s->rpc_free && s->qnn.memRegister && s->qnn.memDeRegister) {
        size_t total_rpc = 0;
        for (uint32_t i = 0; i < total; ++i) {
            total_rpc += ((g->buf_bytes[i] + 4095u) / 4096u) * 4096u;
        }
        g->rpc_block = s->rpc_alloc(25, 1, (int)total_rpc);
        int fd = g->rpc_block ? s->rpc_to_fd(g->rpc_block) : -1;
        if (fd >= 0) {
            size_t off = 0;
            bool ok = true;
            for (uint32_t i = 0; i < total; ++i) {
                const Qnn_Tensor_t* t = (i < g->num_in) ? &g->in_tensors[i] : &g->out_tensors[i - g->num_in];
                QnnMemHtp_Descriptor_t htp;
                memset(&htp, 0, sizeof(htp));
                htp.type = QNN_HTP_MEM_SHARED_BUFFER;
                htp.size = total_rpc;
                htp.sharedBufferConfig.fd = fd;
                htp.sharedBufferConfig.offset = (uint32_t)off;

                Qnn_MemDescriptor_t desc = QNN_MEM_DESCRIPTOR_INIT;
                desc.memShape.numDim = tensor_rank(t);
                desc.memShape.dimSize = tensor_dims(t);
                desc.dataType = g->dtypes[i];
                desc.memType = QNN_MEM_TYPE_CUSTOM;
                desc.customInfo = &htp;
                if (s->qnn.memRegister(g->context, &desc, 1, &g->mem_handles[i]) != QNN_SUCCESS) {
                    ok = false;
                    break;
                }
                g->host_bufs[i] = (uint8_t*)g->rpc_block + off;
                off += ((g->buf_bytes[i] + 4095u) / 4096u) * 4096u;
            }
            if (ok) {
                g->use_shared = true;
                LOGI("graph %s shared memory ready: %.2f MB", g->graph_name, (double)total_rpc / (1024.0 * 1024.0));
            } else {
                g->use_shared = true;
                deregister_graph_shared(s, g);
                memset(g->host_bufs, 0, total * sizeof(void*));
                s->rpc_free(g->rpc_block);
                g->rpc_block = NULL;
            }
        } else if (g->rpc_block) {
            s->rpc_free(g->rpc_block);
            g->rpc_block = NULL;
        }
    }

    if (!g->use_shared) {
        for (uint32_t i = 0; i < total; ++i) {
            g->host_bufs[i] = calloc(1, g->buf_bytes[i]);
            if (!g->host_bufs[i]) return false;
        }
        LOGI("graph %s copy buffer mode ready", g->graph_name);
    }

    prepare_graph_exec(g);
    return true;
}

static bool exec_graph(CohereQnnSession* s, QnnGraphState* g) {
    Qnn_ErrorHandle_t rc = s->qnn.graphExecute(
        g->graph, g->exec_in, g->num_in, g->exec_out, g->num_out, NULL, NULL);
    if (rc != QNN_SUCCESS && g->use_shared) {
        if (fallback_graph_to_raw(s, g)) {
            rc = s->qnn.graphExecute(
                g->graph, g->exec_in, g->num_in, g->exec_out, g->num_out, NULL, NULL);
        }
    }
    if (rc != QNN_SUCCESS) {
        LOGE("graphExecute(%s) failed: %lu", g->graph_name ? g->graph_name : "?", (unsigned long)rc);
        return false;
    }
    return true;
}

static bool apply_perf_mode_locked(CohereQnnSession* s, bool burst) {
    if (!s->has_power_config || !s->htp_perf_infra || !s->htp_perf_infra->setPowerConfig) return false;

    QnnHtpPerfInfrastructure_PowerConfig_t dcvs;
    memset(&dcvs, 0, sizeof(dcvs));
    dcvs.option = QNN_HTP_PERF_INFRASTRUCTURE_POWER_CONFIGOPTION_DCVS_V3;
    dcvs.dcvsV3Config.contextId = s->power_config_id;
    dcvs.dcvsV3Config.setDcvsEnable = 1;
    dcvs.dcvsV3Config.setSleepLatency = 1;
    dcvs.dcvsV3Config.setBusParams = 1;
    dcvs.dcvsV3Config.setCoreParams = 1;

    QnnHtpPerfInfrastructure_PowerConfig_t rpc_poll;
    memset(&rpc_poll, 0, sizeof(rpc_poll));
    rpc_poll.option = QNN_HTP_PERF_INFRASTRUCTURE_POWER_CONFIGOPTION_RPC_POLLING_TIME;

    QnnHtpPerfInfrastructure_PowerConfig_t rpc_lat;
    memset(&rpc_lat, 0, sizeof(rpc_lat));
    rpc_lat.option = QNN_HTP_PERF_INFRASTRUCTURE_POWER_CONFIGOPTION_RPC_CONTROL_LATENCY;

    if (burst) {
        dcvs.dcvsV3Config.dcvsEnable = 0;
        dcvs.dcvsV3Config.powerMode = QNN_HTP_PERF_INFRASTRUCTURE_POWERMODE_PERFORMANCE_MODE;
        dcvs.dcvsV3Config.sleepLatency = 40;
        dcvs.dcvsV3Config.busVoltageCornerMin = DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;
        dcvs.dcvsV3Config.busVoltageCornerTarget = DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;
        dcvs.dcvsV3Config.busVoltageCornerMax = DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;
        dcvs.dcvsV3Config.coreVoltageCornerMin = DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;
        dcvs.dcvsV3Config.coreVoltageCornerTarget = DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;
        dcvs.dcvsV3Config.coreVoltageCornerMax = DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;
        rpc_poll.rpcPollingTimeConfig = 1000;
        rpc_lat.rpcControlLatencyConfig = 100;
    } else {
        dcvs.dcvsV3Config.dcvsEnable = 1;
        dcvs.dcvsV3Config.powerMode = QNN_HTP_PERF_INFRASTRUCTURE_POWERMODE_POWER_SAVER_AGGRESSIVE_MODE;
        dcvs.dcvsV3Config.sleepLatency = 1000;
        dcvs.dcvsV3Config.busVoltageCornerMin = DCVS_VOLTAGE_VCORNER_MIN_VOLTAGE_CORNER;
        dcvs.dcvsV3Config.busVoltageCornerTarget = DCVS_VOLTAGE_VCORNER_SVS;
        dcvs.dcvsV3Config.busVoltageCornerMax = DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;
        dcvs.dcvsV3Config.coreVoltageCornerMin = DCVS_VOLTAGE_VCORNER_MIN_VOLTAGE_CORNER;
        dcvs.dcvsV3Config.coreVoltageCornerTarget = DCVS_VOLTAGE_VCORNER_SVS;
        dcvs.dcvsV3Config.coreVoltageCornerMax = DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;
        rpc_poll.rpcPollingTimeConfig = 0;
        rpc_lat.rpcControlLatencyConfig = 1000;
    }

    const QnnHtpPerfInfrastructure_PowerConfig_t* configs[] = {&dcvs, &rpc_poll, &rpc_lat, NULL};
    if (s->htp_perf_infra->setPowerConfig(s->power_config_id, configs) != QNN_SUCCESS) {
        return false;
    }
    s->perf_is_burst = burst;

    if (!burst) {
        QnnHtpPerfInfrastructure_PowerConfig_t hmx_to;
        memset(&hmx_to, 0, sizeof(hmx_to));
        hmx_to.option = QNN_HTP_PERF_INFRASTRUCTURE_POWER_CONFIGOPTION_HMX_TIMEOUT_INTERVAL_US;
        hmx_to.hmxTimeoutIntervalUsConfig = 10000;
        const QnnHtpPerfInfrastructure_PowerConfig_t* hmx_cfg[] = {&hmx_to, NULL};
        s->htp_perf_infra->setPowerConfig(s->power_config_id, hmx_cfg);
    }
    return true;
}

static void init_perf_locked(CohereQnnSession* s) {
    if (s->has_power_config || !s->has_qnn || !s->qnn.deviceGetInfrastructure) return;
    QnnDevice_Infrastructure_t device_infra = NULL;
    if (s->qnn.deviceGetInfrastructure(&device_infra) != QNN_SUCCESS || !device_infra) return;
    QnnHtpDevice_Infrastructure_t* htp_infra = (QnnHtpDevice_Infrastructure_t*)device_infra;
    s->htp_perf_infra = &htp_infra->perfInfra;
    if (!s->htp_perf_infra || !s->htp_perf_infra->createPowerConfigId || !s->htp_perf_infra->setPowerConfig) return;

    uint32_t pid = 0;
    if (s->htp_perf_infra->createPowerConfigId(0, 0, &pid) != QNN_SUCCESS) return;
    s->power_config_id = pid;
    s->has_power_config = true;
    apply_perf_mode_locked(s, false);
}

static void end_perf_locked(CohereQnnSession* s) {
    if (s->has_power_config) {
        if (s->perf_is_burst) apply_perf_mode_locked(s, false);
        if (s->htp_perf_infra && s->htp_perf_infra->destroyPowerConfigId) {
            s->htp_perf_infra->destroyPowerConfigId(s->power_config_id);
        }
    }
    s->has_power_config = false;
    s->perf_is_burst = false;
    s->power_config_id = 0;
}

static void destroy_session(CohereQnnSession* s) {
    if (!s) return;
    end_perf_locked(s);
    destroy_graph(s, &s->dec);
    destroy_graph(s, &s->enc);
    if (s->has_qnn) {
        if (s->device && s->qnn.deviceFree) s->qnn.deviceFree(s->device);
        if (s->backend && s->qnn.backendFree) s->qnn.backendFree(s->backend);
        if (s->log_handle && s->qnn.logFree) s->qnn.logFree(s->log_handle);
    }
    if (s->rpc_lib) dlclose(s->rpc_lib);
    if (s->htp_lib) dlclose(s->htp_lib);
    if (s->sys_lib) dlclose(s->sys_lib);
    pthread_mutex_destroy(&s->lock);
    free(s);
}

static void write_f32_buf(const QnnGraphState* g, int slot, const float* src, size_t elems) {
    if (g->dtypes[slot] == QNN_DATATYPE_FLOAT_32) {
        memcpy(g->host_bufs[slot], src, elems * sizeof(float));
    } else {
        uint16_t* dst = (uint16_t*)g->host_bufs[slot];
        for (size_t i = 0; i < elems; ++i) dst[i] = f32_to_f16(src[i]);
    }
}

static void copy_between_graphs(
    const QnnGraphState* sg, int sslot,
    const QnnGraphState* dg, int dslot,
    size_t elems) {
    if (sg->dtypes[sslot] == dg->dtypes[dslot]) {
        memcpy(dg->host_bufs[dslot], sg->host_bufs[sslot], sg->buf_bytes[sslot]);
        return;
    }
    if (sg->dtypes[sslot] == QNN_DATATYPE_FLOAT_32) {
        const float* src = (const float*)sg->host_bufs[sslot];
        uint16_t* dst = (uint16_t*)dg->host_bufs[dslot];
        for (size_t i = 0; i < elems; ++i) dst[i] = f32_to_f16(src[i]);
    } else {
        const uint16_t* src = (const uint16_t*)sg->host_bufs[sslot];
        float* dst = (float*)dg->host_bufs[dslot];
        for (size_t i = 0; i < elems; ++i) dst[i] = f16_to_f32(src[i]);
    }
}

static void update_self_kv_layer(const QnnGraphState* dec, int src_slot, int dst_slot, uint32_t offset) {
    // src: [1, DEC_KV_HEADS, 1, DEC_HEAD_DIM], dst: [1, DEC_KV_HEADS, DEC_MAX_SEQ, DEC_HEAD_DIM]
    if (dec->dtypes[src_slot] == dec->dtypes[dst_slot]) {
        size_t bpe = dtype_bpe(dec->dtypes[src_slot]);
        size_t row_bytes = DEC_HEAD_DIM * bpe;
        const uint8_t* src = (const uint8_t*)dec->host_bufs[src_slot];
        uint8_t* dst = (uint8_t*)dec->host_bufs[dst_slot];
        for (uint32_t h = 0; h < DEC_KV_HEADS; ++h) {
            size_t dst_off = ((size_t)h * DEC_MAX_SEQ + offset) * row_bytes;
            size_t src_off = (size_t)h * row_bytes;
            memcpy(dst + dst_off, src + src_off, row_bytes);
        }
    } else if (dec->dtypes[src_slot] == QNN_DATATYPE_FLOAT_32) {
        const float* src = (const float*)dec->host_bufs[src_slot];
        uint16_t* dst = (uint16_t*)dec->host_bufs[dst_slot];
        for (uint32_t h = 0; h < DEC_KV_HEADS; ++h) {
            size_t dst_off = ((size_t)h * DEC_MAX_SEQ + offset) * DEC_HEAD_DIM;
            size_t src_off = (size_t)h * DEC_HEAD_DIM;
            for (uint32_t d = 0; d < DEC_HEAD_DIM; ++d) dst[dst_off + d] = f32_to_f16(src[src_off + d]);
        }
    } else {
        const uint16_t* src = (const uint16_t*)dec->host_bufs[src_slot];
        float* dst = (float*)dec->host_bufs[dst_slot];
        for (uint32_t h = 0; h < DEC_KV_HEADS; ++h) {
            size_t dst_off = ((size_t)h * DEC_MAX_SEQ + offset) * DEC_HEAD_DIM;
            size_t src_off = (size_t)h * DEC_HEAD_DIM;
            for (uint32_t d = 0; d < DEC_HEAD_DIM; ++d) dst[dst_off + d] = f16_to_f32(src[src_off + d]);
        }
    }
}

static int32_t argmax_logits(const QnnGraphState* dec, int slot) {
    int32_t best_id = 0;
    float best_val = -1e30f;
    if (dec->dtypes[slot] == QNN_DATATYPE_FLOAT_32) {
        const float* p = (const float*)dec->host_bufs[slot];
        for (uint32_t i = 0; i < VOCAB_SIZE; ++i) {
            if (p[i] > best_val) {
                best_val = p[i];
                best_id = (int32_t)i;
            }
        }
    } else {
        const uint16_t* p = (const uint16_t*)dec->host_bufs[slot];
        for (uint32_t i = 0; i < VOCAB_SIZE; ++i) {
            float v = f16_to_f32(p[i]);
            if (v > best_val) {
                best_val = v;
                best_id = (int32_t)i;
            }
        }
    }
    return best_id;
}

static uint32_t subsampling_out_len(uint32_t mel_frames) {
    uint32_t l = mel_frames;
    for (int i = 0; i < 3; ++i) {
        l = (l + 2u - 3u) / 2u + 1u;
    }
    if (l < 1u) l = 1u;
    if (l > ENC_OUT_FRAMES) l = ENC_OUT_FRAMES;
    return l;
}

static int parse_layer_index(const char* name, const char* prefix) {
    size_t plen = strlen(prefix);
    if (strncmp(name, prefix, plen) != 0) return -1;
    const char* rest = name + plen;
    if (rest[0] >= '0' && rest[0] <= '3' && rest[1] == '\0') {
        return rest[0] - '0';
    }
    return -1;
}

static bool bind_encoder_slots(CohereQnnSession* s) {
    s->e_mel = s->e_attn_mask = s->e_conv_mask = -1;
    for (uint32_t l = 0; l < DEC_LAYERS; ++l) s->e_cross_k[l] = s->e_cross_v[l] = -1;

    for (uint32_t i = 0; i < s->enc.num_in; ++i) {
        const char* name = tensor_name(&s->enc.in_tensors[i]);
        size_t elems = tensor_elems(&s->enc.in_tensors[i]);
        if (strcmp(name, "mel") == 0 && elems == EXPECTED_MEL_ELEMS) s->e_mel = (int)i;
        else if (strcmp(name, "enc_attn_mask") == 0 && elems == EXPECTED_ENC_ATTN_ELEMS) s->e_attn_mask = (int)i;
        else if (strcmp(name, "enc_conv_mask") == 0 && elems == EXPECTED_ENC_CONV_ELEMS) s->e_conv_mask = (int)i;
    }
    for (uint32_t i = 0; i < s->enc.num_out; ++i) {
        const char* name = tensor_name(&s->enc.out_tensors[i]);
        size_t elems = tensor_elems(&s->enc.out_tensors[i]);
        uint32_t slot = s->enc.num_in + i;
        int lk = parse_layer_index(name, "cross_k_");
        int lv = parse_layer_index(name, "cross_v_");
        if (lk >= 0 && elems == EXPECTED_CROSS_ELEMS) s->e_cross_k[lk] = (int)slot;
        else if (lv >= 0 && elems == EXPECTED_CROSS_ELEMS) s->e_cross_v[lv] = (int)slot;
    }

    if (s->e_mel < 0 || s->e_attn_mask < 0 || s->e_conv_mask < 0) return false;
    for (uint32_t l = 0; l < DEC_LAYERS; ++l) {
        if (s->e_cross_k[l] < 0 || s->e_cross_v[l] < 0) return false;
    }
    return true;
}

static bool bind_decoder_slots(CohereQnnSession* s) {
    s->d_token = s->d_cos = s->d_sin = s->d_self_mask = s->d_cross_mask = s->d_logits = -1;
    for (uint32_t l = 0; l < DEC_LAYERS; ++l) {
        s->d_self_k[l] = s->d_self_v[l] = -1;
        s->d_cross_k[l] = s->d_cross_v[l] = -1;
        s->d_new_k[l] = s->d_new_v[l] = -1;
    }

    for (uint32_t i = 0; i < s->dec.num_in; ++i) {
        const char* name = tensor_name(&s->dec.in_tensors[i]);
        size_t elems = tensor_elems(&s->dec.in_tensors[i]);
        if (strcmp(name, "token") == 0 && elems == 1) s->d_token = (int)i;
        else if (strcmp(name, "cos") == 0 && elems == DEC_HEAD_DIM) s->d_cos = (int)i;
        else if (strcmp(name, "sin") == 0 && elems == DEC_HEAD_DIM) s->d_sin = (int)i;
        else if (strcmp(name, "self_mask") == 0 && elems == DEC_SELF_MASK_LEN) s->d_self_mask = (int)i;
        else if (strcmp(name, "cross_mask") == 0 && elems == ENC_OUT_FRAMES) s->d_cross_mask = (int)i;
        else {
            int l;
            if ((l = parse_layer_index(name, "self_k_")) >= 0 && elems == EXPECTED_SELF_ELEMS) s->d_self_k[l] = (int)i;
            else if ((l = parse_layer_index(name, "self_v_")) >= 0 && elems == EXPECTED_SELF_ELEMS) s->d_self_v[l] = (int)i;
            else if ((l = parse_layer_index(name, "cross_k_")) >= 0 && elems == EXPECTED_CROSS_ELEMS) s->d_cross_k[l] = (int)i;
            else if ((l = parse_layer_index(name, "cross_v_")) >= 0 && elems == EXPECTED_CROSS_ELEMS) s->d_cross_v[l] = (int)i;
        }
    }
    for (uint32_t i = 0; i < s->dec.num_out; ++i) {
        const char* name = tensor_name(&s->dec.out_tensors[i]);
        size_t elems = tensor_elems(&s->dec.out_tensors[i]);
        uint32_t slot = s->dec.num_in + i;
        if (strcmp(name, "logits") == 0 && elems == VOCAB_SIZE) s->d_logits = (int)slot;
        else {
            int l;
            if ((l = parse_layer_index(name, "new_k_")) >= 0 && elems == EXPECTED_NEW_KV_ELEMS) s->d_new_k[l] = (int)slot;
            else if ((l = parse_layer_index(name, "new_v_")) >= 0 && elems == EXPECTED_NEW_KV_ELEMS) s->d_new_v[l] = (int)slot;
        }
    }

    if (s->d_token < 0 || s->d_cos < 0 || s->d_sin < 0 ||
        s->d_self_mask < 0 || s->d_cross_mask < 0 || s->d_logits < 0) return false;
    for (uint32_t l = 0; l < DEC_LAYERS; ++l) {
        if (s->d_self_k[l] < 0 || s->d_self_v[l] < 0 ||
            s->d_cross_k[l] < 0 || s->d_cross_v[l] < 0 ||
            s->d_new_k[l] < 0 || s->d_new_v[l] < 0) return false;
    }
    return true;
}

static void init_rope_tables(CohereQnnSession* s) {
    uint32_t half = DEC_HEAD_DIM / 2u;
    double inv_freq[DEC_HEAD_DIM / 2u];
    for (uint32_t j = 0; j < half; ++j) {
        inv_freq[j] = 1.0 / pow(ROPE_THETA, (double)(2u * j) / (double)DEC_HEAD_DIM);
    }
    for (uint32_t pos = 0; pos < DEC_MAX_SEQ; ++pos) {
        for (uint32_t j = 0; j < half; ++j) {
            double ang = (double)pos * inv_freq[j];
            float c = (float)cos(ang);
            float sn = (float)sin(ang);
            s->rope_cos[pos][j] = c;
            s->rope_cos[pos][j + half] = c;
            s->rope_sin[pos][j] = sn;
            s->rope_sin[pos][j + half] = sn;
        }
    }
}

JNIEXPORT void JNICALL
Java_com_voicerewriter_CohereQnn_nativePrependAdspPath(JNIEnv* env, jclass cls, jstring jdir) {
    (void)cls;
    if (!jdir) return;
    const char* dir = (*env)->GetStringUTFChars(env, jdir, NULL);
    if (!dir) return;

    const char* existing = getenv("ADSP_LIBRARY_PATH");
    if (!existing || existing[0] == '\0') {
        size_t need = strlen(dir) + 64;
        char* buf = (char*)malloc(need);
        if (buf) {
            snprintf(buf, need, "%s;/system/lib/rfsa/adsp;/system/vendor/lib/rfsa/adsp;/dsp", dir);
            setenv("ADSP_LIBRARY_PATH", buf, 1);
            free(buf);
        }
    } else if (!strstr(existing, dir)) {
        size_t need = strlen(dir) + strlen(existing) + 4;
        char* buf = (char*)malloc(need);
        if (buf) {
            snprintf(buf, need, "%s;%s", dir, existing);
            setenv("ADSP_LIBRARY_PATH", buf, 1);
            free(buf);
        }
    }
    (*env)->ReleaseStringUTFChars(env, jdir, dir);
}

JNIEXPORT jlong JNICALL
Java_com_voicerewriter_CohereQnn_nativeOpen(
    JNIEnv* env, jclass cls, jstring jencPath, jstring jdecPath) {
    (void)cls;
    if (!jencPath || !jdecPath) return 0L;
    const char* enc_path = (*env)->GetStringUTFChars(env, jencPath, NULL);
    const char* dec_path = (*env)->GetStringUTFChars(env, jdecPath, NULL);
    if (!enc_path || !dec_path) {
        if (enc_path) (*env)->ReleaseStringUTFChars(env, jencPath, enc_path);
        if (dec_path) (*env)->ReleaseStringUTFChars(env, jdecPath, dec_path);
        return 0L;
    }

    CohereQnnSession* s = (CohereQnnSession*)calloc(1, sizeof(CohereQnnSession));
    if (!s) goto done_release;
    pthread_mutex_init(&s->lock, NULL);
    init_rope_tables(s);

    s->htp_lib = dlopen("libQnnHtp.so", RTLD_NOW | RTLD_LOCAL);
    s->sys_lib = dlopen("libQnnSystem.so", RTLD_NOW | RTLD_LOCAL);
    if (!s->htp_lib || !s->sys_lib) {
        LOGE("dlopen QNN libs failed: %s", dlerror());
        goto fail;
    }

    QnnGetProvidersFn get_p = (QnnGetProvidersFn)dlsym(s->htp_lib, "QnnInterface_getProviders");
    QnnSysGetProvidersFn get_sp = (QnnSysGetProvidersFn)dlsym(s->sys_lib, "QnnSystemInterface_getProviders");
    if (!get_p || !get_sp) {
        LOGE("dlsym QNN providers failed");
        goto fail;
    }

    const QnnInterface_t** plist = NULL;
    uint32_t pcount = 0;
    if (get_p(&plist, &pcount) != QNN_SUCCESS || !plist || pcount == 0) goto fail;
    s->qnn = plist[0]->QNN_INTERFACE_VER_NAME;
    s->has_qnn = true;

    const QnnSystemInterface_t** splist = NULL;
    uint32_t spcount = 0;
    if (get_sp(&splist, &spcount) != QNN_SUCCESS || !splist || spcount == 0) goto fail;
    const QNN_SYSTEM_INTERFACE_VER_TYPE* sys = &splist[0]->QNN_SYSTEM_INTERFACE_VER_NAME;

    if (s->qnn.logCreate) {
        s->qnn.logCreate(qnn_log_callback, QNN_LOG_LEVEL_WARN, &s->log_handle);
    }
    if (!s->qnn.backendCreate || s->qnn.backendCreate(s->log_handle, NULL, &s->backend) != QNN_SUCCESS) {
        LOGE("backendCreate failed");
        goto fail;
    }
    if (s->qnn.deviceCreate && s->qnn.deviceCreate(s->log_handle, NULL, &s->device) != QNN_SUCCESS) {
        LOGE("deviceCreate failed");
        goto fail;
    }

    s->rpc_lib = dlopen("libcdsprpc.so", RTLD_NOW | RTLD_LOCAL);
    if (s->rpc_lib) {
        s->rpc_alloc = (RpcMemAllocFn)dlsym(s->rpc_lib, "rpcmem_alloc");
        s->rpc_to_fd = (RpcMemToFdFn)dlsym(s->rpc_lib, "rpcmem_to_fd");
        s->rpc_free = (RpcMemFreeFn)dlsym(s->rpc_lib, "rpcmem_free");
    }

    if (!load_graph_from_file(s, sys, enc_path, &s->enc)) goto fail;
    if (!load_graph_from_file(s, sys, dec_path, &s->dec)) goto fail;
    if (!bind_encoder_slots(s)) {
        LOGE("unexpected Cohere encoder QNN tensor signature");
        goto fail;
    }
    if (!bind_decoder_slots(s)) {
        LOGE("unexpected Cohere decoder QNN tensor signature");
        goto fail;
    }
    init_perf_locked(s);

    (*env)->ReleaseStringUTFChars(env, jencPath, enc_path);
    (*env)->ReleaseStringUTFChars(env, jdecPath, dec_path);
    return (jlong)(intptr_t)s;

fail:
    destroy_session(s);
done_release:
    (*env)->ReleaseStringUTFChars(env, jencPath, enc_path);
    (*env)->ReleaseStringUTFChars(env, jdecPath, dec_path);
    return 0L;
}

JNIEXPORT jintArray JNICALL
Java_com_voicerewriter_CohereQnn_nativeTranscribeWindow(
    JNIEnv* env, jclass cls, jlong handle,
    jfloatArray jmel, jint jvalidMelFrames,
    jintArray jpromptIds, jint jeosId, jint jmaxNewTokens,
    jboolean jdiagnostics) {
    (void)cls;
    CohereQnnSession* s = (CohereQnnSession*)(intptr_t)handle;
    if (!s || !jmel || !jpromptIds || jvalidMelFrames <= 0) return NULL;
    if ((*env)->GetArrayLength(env, jmel) != (jsize)EXPECTED_MEL_ELEMS) return NULL;

    jsize prompt_len = (*env)->GetArrayLength(env, jpromptIds);
    if (prompt_len <= 0 || prompt_len >= (jsize)DEC_MAX_SEQ) return NULL;

    int32_t prompt[16];
    if (prompt_len > 16) return NULL;
    (*env)->GetIntArrayRegion(env, jpromptIds, 0, prompt_len, prompt);

    float* mel_tmp = (float*)malloc(EXPECTED_MEL_ELEMS * sizeof(float));
    float* enc_attn_tmp = (float*)malloc(EXPECTED_ENC_ATTN_ELEMS * sizeof(float));
    if (!mel_tmp || !enc_attn_tmp) {
        free(mel_tmp);
        free(enc_attn_tmp);
        return NULL;
    }
    (*env)->GetFloatArrayRegion(env, jmel, 0, (jsize)EXPECTED_MEL_ELEMS, mel_tmp);

    uint32_t valid_mel = (uint32_t)jvalidMelFrames;
    if (valid_mel > ENC_MEL_FRAMES) valid_mel = ENC_MEL_FRAMES;
    uint32_t valid_enc = subsampling_out_len(valid_mel);

    float enc_conv_tmp[ENC_OUT_FRAMES];
    for (uint32_t c = 0; c < ENC_OUT_FRAMES; ++c) {
        enc_conv_tmp[c] = (c < valid_enc) ? 1.0f : 0.0f;
    }
    for (uint32_t r = 0; r < ENC_OUT_FRAMES; ++r) {
        float* row = enc_attn_tmp + (size_t)r * ENC_OUT_FRAMES;
        for (uint32_t c = 0; c < ENC_OUT_FRAMES; ++c) {
            row[c] = (c < valid_enc) ? 0.0f : MASK_NEG_INF;
        }
    }

    int32_t out_tokens[DEC_MAX_SEQ];
    int32_t n_out = 0;
    bool ok = true;

    pthread_mutex_lock(&s->lock);
    int64_t t0 = now_us();
    if (s->has_power_config) apply_perf_mode_locked(s, true);

    write_f32_buf(&s->enc, s->e_mel, mel_tmp, EXPECTED_MEL_ELEMS);
    write_f32_buf(&s->enc, s->e_attn_mask, enc_attn_tmp, EXPECTED_ENC_ATTN_ELEMS);
    write_f32_buf(&s->enc, s->e_conv_mask, enc_conv_tmp, EXPECTED_ENC_CONV_ELEMS);
    free(mel_tmp);
    free(enc_attn_tmp);
    mel_tmp = NULL;
    enc_attn_tmp = NULL;

    if (!exec_graph(s, &s->enc)) {
        ok = false;
        goto unlock;
    }
    int64_t t_enc = now_us();

    // 인코더 출력 cross K/V를 디코더 입력 버퍼로 복사하고 self KV 캐시를 0으로 초기화한다.
    for (uint32_t l = 0; l < DEC_LAYERS; ++l) {
        copy_between_graphs(&s->enc, s->e_cross_k[l], &s->dec, s->d_cross_k[l], EXPECTED_CROSS_ELEMS);
        copy_between_graphs(&s->enc, s->e_cross_v[l], &s->dec, s->d_cross_v[l], EXPECTED_CROSS_ELEMS);
        memset(s->dec.host_bufs[s->d_self_k[l]], 0, s->dec.buf_bytes[s->d_self_k[l]]);
        memset(s->dec.host_bufs[s->d_self_v[l]], 0, s->dec.buf_bytes[s->d_self_v[l]]);
    }

    float cross_mask[ENC_OUT_FRAMES];
    for (uint32_t c = 0; c < ENC_OUT_FRAMES; ++c) {
        cross_mask[c] = (c < valid_enc) ? 0.0f : MASK_NEG_INF;
    }
    write_f32_buf(&s->dec, s->d_cross_mask, cross_mask, ENC_OUT_FRAMES);

    uint32_t max_new = (jmaxNewTokens > 0) ? (uint32_t)jmaxNewTokens : 32u;
    uint32_t max_steps = (uint32_t)prompt_len + max_new;
    if (max_steps > DEC_MAX_SEQ) max_steps = DEC_MAX_SEQ;

    float self_mask[DEC_SELF_MASK_LEN];
    int32_t cur_tok = prompt[0];
    uint32_t steps_run = 0;

    for (uint32_t offset = 0; offset < max_steps; ++offset) {
        if (offset < (uint32_t)prompt_len) {
            cur_tok = prompt[offset];
        }
        if (s->dec.dtypes[s->d_token] == QNN_DATATYPE_INT_64) {
            int64_t v = (int64_t)cur_tok;
            memcpy(s->dec.host_bufs[s->d_token], &v, sizeof(v));
        } else {
            memcpy(s->dec.host_bufs[s->d_token], &cur_tok, sizeof(cur_tok));
        }
        write_f32_buf(&s->dec, s->d_cos, s->rope_cos[offset], DEC_HEAD_DIM);
        write_f32_buf(&s->dec, s->d_sin, s->rope_sin[offset], DEC_HEAD_DIM);

        for (uint32_t i = 0; i < DEC_MAX_SEQ; ++i) {
            self_mask[i] = (i < offset) ? 0.0f : MASK_NEG_INF;
        }
        self_mask[DEC_MAX_SEQ] = 0.0f; // 마지막 슬롯: 현재 토큰 자신
        write_f32_buf(&s->dec, s->d_self_mask, self_mask, DEC_SELF_MASK_LEN);

        if (!exec_graph(s, &s->dec)) {
            ok = false;
            goto unlock;
        }
        steps_run++;

        for (uint32_t l = 0; l < DEC_LAYERS; ++l) {
            update_self_kv_layer(&s->dec, s->d_new_k[l], s->d_self_k[l], offset);
            update_self_kv_layer(&s->dec, s->d_new_v[l], s->d_self_v[l], offset);
        }

        if (offset + 1u >= (uint32_t)prompt_len) {
            int32_t next_tok = argmax_logits(&s->dec, s->d_logits);
            if (next_tok == (int32_t)jeosId) break;
            out_tokens[n_out++] = next_tok;
            cur_tok = next_tok;
        }
    }

    int64_t t_end = now_us();
    if (jdiagnostics == JNI_TRUE) {
        LOGI("QNN timing ms: enc %.1f, dec %.1f (%u steps -> %d tok), total %.1f (valid_mel=%u, valid_enc=%u)",
             (double)(t_enc - t0) / 1000.0,
             (double)(t_end - t_enc) / 1000.0,
             steps_run, n_out,
             (double)(t_end - t0) / 1000.0,
             valid_mel, valid_enc);
    }

unlock:
    if (s->perf_is_burst) apply_perf_mode_locked(s, false);
    pthread_mutex_unlock(&s->lock);

    if (!ok) return NULL;
    jintArray res = (*env)->NewIntArray(env, n_out);
    if (!res) return NULL;
    if (n_out > 0) {
        (*env)->SetIntArrayRegion(env, res, 0, n_out, out_tokens);
    }
    return res;
}

JNIEXPORT void JNICALL
Java_com_voicerewriter_CohereQnn_nativeClose(JNIEnv* env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    CohereQnnSession* s = (CohereQnnSession*)(intptr_t)handle;
    if (!s) return;
    pthread_mutex_lock(&s->lock);
    pthread_mutex_unlock(&s->lock);
    destroy_session(s);
}
