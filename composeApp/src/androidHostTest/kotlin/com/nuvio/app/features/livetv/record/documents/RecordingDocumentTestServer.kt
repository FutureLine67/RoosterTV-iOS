package com.nuvio.app.features.livetv.record.documents

import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Owned local socket: no server delay timer can masquerade as client cancellation. */
internal class RecordingDocumentTestServer(private val headers:Boolean=true):AutoCloseable {
    private val listener=ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))
    private val accepted=AtomicReference<Socket?>()
    val ready=CompletableDeferred<Unit>()
    val peerClosed=CompletableDeferred<Unit>()
    val url="http://127.0.0.1:${listener.localPort}/catalog"
    private val worker=thread(name="owned-metadata-stall",isDaemon=true){
        try {
            listener.accept().use { socket ->
                accepted.set(socket)
                val input=socket.getInputStream()
                var tail="";var bytes=0
                while(!tail.endsWith("\r\n\r\n")){
                    val next=input.read();check(next>=0&&++bytes<32*1024);tail=(tail+next.toChar()).takeLast(4)
                }
                if(headers)socket.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\nContent-Length: 1024\r\nContent-Type: application/json\r\n\r\n{".toByteArray());flush()
                }
                ready.complete(Unit)
                try {check(input.read()==-1)}catch(_:IOException){}
                peerClosed.complete(Unit)
            }
        } catch(failure:Exception){ready.completeExceptionally(failure);peerClosed.completeExceptionally(failure)}
    }
    override fun close(){
        runCatching{accepted.get()?.close()};runCatching{listener.close()};worker.join(3_000)
        check(!worker.isAlive){"Owned metadata server did not retire"}
    }
}
