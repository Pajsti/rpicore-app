package cz.rpicore.app.core.net

import okhttp3.Interceptor
import okhttp3.OkHttpClient

/**
 * Server rpicore je `BaseHTTPServer` s HTTP/1.0: po každé odpovědi zavře spojení, ale nepošle
 * `Connection: close`. OkHttp by takové spojení vrátil do poolu a další požadavek by skončil
 * „unexpected end of stream“ – a protože automatické opakování OkHttp je vypnuté (UNSAFE akce),
 * nikdo by to nezachránil. Proto každý požadavek žádá o uzavření spojení; pool tak nedrží mrtvá spojení.
 */
object Http10 {
    val closeInterceptor = Interceptor { chain ->
        // BridgeInterceptor už nastavil „Keep-Alive“ – přepsat vždy.
        chain.proceed(chain.request().newBuilder().header("Connection", "close").build())
    }

    fun client(): OkHttpClient = OkHttpClient.Builder().addNetworkInterceptor(closeInterceptor).build()
}
