package com.nuvio.app.features.livetv

import android.app.Application
import com.nuvio.app.features.livetv.ondemand.*
import kotlinx.coroutines.CancellationException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.zip.GZIPOutputStream
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=Application::class)
class OnDemandGenreReaderTest {
    @get:Rule val temporary=TemporaryFolder()
    private fun gzip(text:String):File=temporary.newFile().apply {
        GZIPOutputStream(outputStream()).use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    @Test fun actualGzipIsStreamedThroughEofAndAChangedOwnerCannotContinue(){
        val file=gzip("m\t42\t2024\t28\tFilm\r\ns\t43\t2023\t35\tShow\n")
        val rows=OnDemandGenreReader.rows(file,{true}){it.toList()}
        assertEquals(listOf("42","43"),rows.map{it.tmdb})
        assertFailsWith<CancellationException>{OnDemandGenreReader.rows(file,{false}){it.toList()}}
    }

    @Test fun decodedBytesLongLinesAndBlankLineFloodsHaveRealStreamingLimits(){
        val unicode=gzip("m\t42\t2024\t28\t"+"☃".repeat(24)+"\n")
        assertFailsWith<IOException>{OnDemandGenreReader.rows(unicode,{true},maxDecoded=64){it.toList()}}
        val long=gzip("m\t42\t2024\t28\t"+"x".repeat(OnDemandGenreFeed.MAX_LINE))
        assertFailsWith<IllegalArgumentException>{OnDemandGenreReader.rows(long,{true}){it.toList()}}
        val blank=gzip("\n".repeat(8))
        assertFailsWith<IllegalArgumentException>{OnDemandGenreReader.rows(blank,{true},maxLines=4){it.toList()}}
    }

    @Test fun corruptCrcAndInvalidUtf8CannotBecomeAPartiallyAcceptedIndex(){
        val crc=gzip("m\t42\t2024\t28\tFilm\n")
        val bytes=crc.readBytes();bytes[bytes.lastIndex]=(bytes.last()+1).toByte();crc.writeBytes(bytes)
        assertFailsWith<IOException>{OnDemandGenreReader.rows(crc,{true}){it.toList()}}
        val bad=temporary.newFile()
        GZIPOutputStream(bad.outputStream()).use{it.write(byteArrayOf(0xc3.toByte(),0x28))}
        assertFailsWith<IOException>{OnDemandGenreReader.rows(bad,{true}){it.toList()}}
    }
}
