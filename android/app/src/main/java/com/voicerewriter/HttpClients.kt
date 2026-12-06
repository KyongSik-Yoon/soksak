package com.voicerewriter

import okhttp3.OkHttpClient

/**
 * 앱 전역에서 커넥션 풀과 디스패처 스레드풀을 공유하기 위한 공용 기본 OkHttp 클라이언트.
 * 개별 타임아웃·리다이렉트 정책이 필요한 호출부는 [shared].newBuilder()로 파생 인스턴스를 만든다.
 */
internal object HttpClients {
    val shared: OkHttpClient by lazy { OkHttpClient.Builder().build() }
}
