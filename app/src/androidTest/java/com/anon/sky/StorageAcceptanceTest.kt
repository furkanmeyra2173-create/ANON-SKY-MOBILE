package com.anon.sky

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.anon.sky.files.LocalPreviewServer
import com.anon.sky.files.WorkspaceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Socket
import java.net.URL

/**
 * On-device checks for the unified storage engine (shared storage + SAF).
 * They call the same WorkspaceStore / LocalPreviewServer code the agent uses.
 */
@RunWith(AndroidJUnit4::class)
class StorageAcceptanceTest {
    private lateinit var context: Context
    private lateinit var store: WorkspaceStore

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        store = WorkspaceStore(context)
        assumeTrue("Tüm dosyalara erişim izni (MANAGE_EXTERNAL_STORAGE) verilmeli", store.hasSharedAccess())
    }

    @Test
    fun sharedStorage_showsAllStandardFolders() {
        val names = store.list("").getOrThrow().map { it.name }.toSet()
        val required = listOf("Documents", "Download", "Pictures", "Movies", "Music", "DCIM")
        val missing = required.filterNot { it in names }
        assertTrue("Eksik ortak klasörler: $missing; mevcut: $names", missing.isEmpty())
        for (folder in required) {
            assertTrue("$folder listelenemedi", store.list(folder).isSuccess)
        }
    }

    @Test
    fun sharedStorage_crudAcrossStandardFolders() {
        val id = System.currentTimeMillis().toString().takeLast(8)
        val base = "Documents/anon_sky_test_$id"
        val moved = "Download/anon_sky_moved_$id.txt"
        val pic = "Pictures/anon_sky_test_$id.txt"
        val mov = "Movies/anon_sky_test_$id.txt"
        val mus = "Music/anon_sky_test_$id.txt"
        try {
            // Create, read, edit, restore previous version.
            store.writeText("$base/hello.txt", "merhaba").getOrThrow()
            assertEquals("merhaba", store.readText("$base/hello.txt").getOrThrow())
            store.writeText("$base/hello.txt", "düzenlendi").getOrThrow()
            assertEquals("düzenlendi", store.readText("$base/hello.txt").getOrThrow())
            store.restore("$base/hello.txt").getOrThrow()
            assertEquals("merhaba", store.readText("$base/hello.txt").getOrThrow())

            // Folder create, copy, rename, folder copy, move to Download.
            store.createFolder("$base/alt").getOrThrow()
            store.copy("$base/hello.txt", "$base/alt/kopya.txt").getOrThrow()
            assertEquals("merhaba", store.readText("$base/alt/kopya.txt").getOrThrow())
            store.rename("$base/alt/kopya.txt", "yeni.txt").getOrThrow()
            assertTrue(store.exists("$base/alt/yeni.txt"))
            assertFalse(store.exists("$base/alt/kopya.txt"))
            store.copy("$base/alt", "$base/alt2").getOrThrow()
            assertEquals("merhaba", store.readText("$base/alt2/yeni.txt").getOrThrow())
            store.move("$base/alt2/yeni.txt", moved).getOrThrow()
            assertTrue(store.exists(moved))
            assertFalse(store.exists("$base/alt2/yeni.txt"))
            assertEquals("merhaba", store.readText(moved).getOrThrow())

            // Pictures, Movies, Music are writable too.
            store.writeText(pic, "resim").getOrThrow()
            store.writeText(mov, "video").getOrThrow()
            store.writeText(mus, "müzik").getOrThrow()
            assertEquals("resim", store.readText(pic).getOrThrow())
            assertEquals("video", store.readText(mov).getOrThrow())
            assertEquals("müzik", store.readText(mus).getOrThrow())

            // Absolute paths are normalized to the shared storage root.
            val absolute = "/storage/emulated/0/Documents/anon_sky_test_$id/hello.txt"
            assertEquals("merhaba", store.readText(absolute).getOrThrow())
        } finally {
            listOf(base, moved, pic, mov, mus).forEach { store.delete(it) }
        }
        assertFalse(store.exists(base))
        assertFalse(store.exists(moved))
        assertFalse(store.exists(pic))
        assertFalse(store.exists(mov))
        assertFalse(store.exists(mus))
    }

    @Test
    fun protectedAppData_isRejected() {
        assertTrue(store.list("Android/data").isFailure)
        assertTrue(store.writeText("Android/obb/test.txt", "x").isFailure)
        assertTrue(store.list("Android/sandbox").isFailure)
    }

    @Test
    fun htmlPreviewServer_servesSavedHtmlAndCssFromDocuments() {
        val id = System.currentTimeMillis().toString().takeLast(8)
        val dir = "Documents/anon_sky_preview_$id"
        try {
            store.writeText(
                "$dir/index.html",
                "<!doctype html><html><head><link rel=\"stylesheet\" href=\"style.css\"></head>" +
                    "<body><h1>Merhaba ANON</h1></body></html>"
            ).getOrThrow()
            store.writeText("$dir/style.css", "h1{color:red}").getOrThrow()
            val url = LocalPreviewServer.createPreview(context, "$dir/index.html").getOrThrow()
            val html = httpGet(url)
            assertTrue("HTML sunulmalı: ${html.take(120)}", html.contains("Merhaba ANON"))
            val css = httpGet(url.substringBeforeLast('/') + "/style.css")
            assertTrue("CSS sunulmalı: $css", css.contains("h1{color:red}"))
            // An edit on disk is served on the next request.
            store.writeText("$dir/index.html", "<h1>Düzeltildi</h1>").getOrThrow()
            assertTrue(httpGet(url).contains("Düzeltildi"))
        } finally {
            store.delete(dir)
        }
    }

    @Test
    fun safTree_crudWhenFolderGranted() {
        val trees = store.trees().filter { it.available }
        assumeTrue("Kalıcı SAF klasörü eklenmemiş", trees.isNotEmpty())
        val alias = trees.first().alias
        val id = System.currentTimeMillis().toString().takeLast(8)
        val base = "$alias/anon_sky_saf_$id"
        try {
            store.createFolder(base).getOrThrow()
            store.writeText("$base/a.txt", "saf veri").getOrThrow()
            assertEquals("saf veri", store.readText("$base/a.txt").getOrThrow())
            store.writeText("$base/a.txt", "saf düzenlendi").getOrThrow()
            store.rename("$base/a.txt", "b.txt").getOrThrow()
            assertTrue(store.exists("$base/b.txt"))
            store.copy("$base/b.txt", "$base/c.txt").getOrThrow()
            store.move("$base/c.txt", "$base/sub/c.txt").getOrThrow()
            assertEquals("saf düzenlendi", store.readText("$base/sub/c.txt").getOrThrow())
            store.delete("$base/b.txt").getOrThrow()
            assertFalse(store.exists("$base/b.txt"))
        } finally {
            store.delete(base)
        }
        assertFalse(store.exists(base))
    }

    private fun httpGet(url: String): String {
        val parsed = URL(url)
        Socket(parsed.host, parsed.port).use { socket ->
            socket.soTimeout = 5000
            val out = socket.getOutputStream()
            out.write("GET ${parsed.path} HTTP/1.1\r\nHost: ${parsed.host}\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            val raw = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8)).readText()
            val status = raw.lineSequence().firstOrNull().orEmpty()
            assertTrue("HTTP 200 bekleniyordu, gelen: $status", status.contains("200"))
            return raw.substringAfter("\r\n\r\n", raw)
        }
    }
}
