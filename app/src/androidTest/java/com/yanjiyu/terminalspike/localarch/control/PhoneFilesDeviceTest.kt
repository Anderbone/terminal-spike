package com.yanjiyu.terminalspike.localarch.control

import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.yanjiyu.terminalspike.TerminalSpikeApplication
import com.yanjiyu.terminalspike.localarch.ArchEnvironment
import com.yanjiyu.terminalspike.localarch.ArchBootstrap
import java.io.File
import kotlinx.coroutines.runBlocking
import java.util.UUID
import java.util.regex.Pattern
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class PhoneFilesDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectedFolderAllowsReadingAndDeletingOnlyCurrentFiles() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phoneFiles") == "true")
        check(Build.MODEL in setOf("SM-G9708", "SM-S911B"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val files = PhoneFiles(instrumentation.targetContext)
        val name = "00-spike-" + UUID.randomUUID().toString().take(12)
        val root = "primary:Download/$name"
        val uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download")
        val args = buildJsonObject { put("folder", root) }
        val resolver = instrumentation.targetContext.contentResolver
        try {
            compose.setContent {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
                    it?.let(files::grant)
                }
                Button(onClick = { picker.launch(uri) }) { Text("Select fixture") }
            }
            compose.onNodeWithText("Select fixture").performClick()
            device.wait(Until.findObject(By.desc(Pattern.compile("New folder|Create folder", Pattern.CASE_INSENSITIVE))), 10000)!!.click()
            device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5000)!!.text = name
            device.wait(Until.findObject(By.text(Pattern.compile("OK", Pattern.CASE_INSENSITIVE))), 5000)!!.click()
            assertNotNull(device.wait(Until.findObject(By.text(name)), 8000))
            device.wait(Until.findObject(By.text(Pattern.compile("Use this folder|使用此文件夹", Pattern.CASE_INSENSITIVE))), 8000)!!.click()
            device.wait(Until.findObject(By.text(Pattern.compile("Allow|允许", Pattern.CASE_INSENSITIVE))), 8000)!!.click()
            compose.waitUntil(8000) { files.folders().any { DocumentsContract.getTreeDocumentId(it) == root } }
            val tree = files.folders().single { DocumentsContract.getTreeDocumentId(it) == root }
            val directory = DocumentsContract.buildDocumentUriUsingTree(tree, root)
            val sample = checkNotNull(DocumentsContract.createDocument(resolver, directory, "text/plain", "example.txt"))
            resolver.openOutputStream(sample)!!.use { it.write("spike\n".toByteArray()) }
            val context = instrumentation.targetContext
            val app = context.applicationContext as TerminalSpikeApplication
            val temporary = File(context.filesDir, "arch-test-tmp")
            val environment = ArchEnvironment(context, File(context.filesDir, "local-arch-device-bootstrap"), temporary,
                prepareShellTools = { rootfs ->
                    ControlToolsInstaller(context).install(rootfs, app.container.localAgentControl.connectionInfo())
                })
            val largest = runBlocking {
                environment.withShell { lease ->
                    val output = ArchBootstrap(File(context.applicationInfo.nativeLibraryDir)).runGuest(
                        lease.lease.installation.rootfs, temporary,
                        listOf("/usr/local/bin/spikectl", "files", "largest", "--folder", root), 45_000,
                    )
                    Json.parseToJsonElement(output.trim()).jsonObject.getValue("result").jsonObject.getValue("largest").jsonArray
                }
            }
            assertEquals("example.txt", largest.single().jsonObject.string("name"))
            val record = files.handle("files.list", args).jsonObject.getValue("entries").jsonArray.single().jsonObject
            assertEquals("example.txt", record.string("name"))
            val file = buildJsonObject { put("folder", root); put("id", record.string("id")) }
            val read = files.handle("files.read", JsonObject(file + ("offset" to JsonPrimitive(0)))).jsonObject
            assertEquals("c3Bpa2UK", read.string("base64"))
            val deletion = JsonObject(file + record.filterKeys { it in setOf("bytes", "modified") })
            assertFails { files.handle("files.delete", JsonObject(deletion + ("bytes" to JsonPrimitive(0)))) }
            assertFails { files.handle("files.list", JsonObject(args + ("id" to JsonPrimitive("primary:Documents")))) }
            assertEquals(JsonPrimitive(true), files.handle("files.delete", deletion))
            assertTrue(files.handle("files.list", args).jsonObject.getValue("entries").jsonArray.isEmpty())
            files.revoke(files.folders().single { DocumentsContract.getTreeDocumentId(it) == root })
            assertFails { files.handle("files.list", args) }
        } finally {
            files.folders().filter { DocumentsContract.getTreeDocumentId(it) == root }.forEach(files::revoke)
            // The UUID folder was created by the picker for this test only.
            device.executeShellCommand("rmdir /sdcard/Download/$name")
        }
    }

    @Test fun allFilesGrantControlsDirectGuestAccess() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("phoneAllFiles")
        assumeTrue(mode in setOf("granted", "revoked"))
        check(Build.MODEL in setOf("SM-G9708", "SM-S911B") && Build.VERSION.SDK_INT >= 30)
        val granted = mode == "granted"
        assertEquals(granted, android.os.Environment.isExternalStorageManager())
        val fixture = UUID.fromString(args.getString("fixture")).toString()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val environment = ArchEnvironment(context, File(context.filesDir, "local-arch-device-bootstrap"),
            File(context.filesDir, "arch-test-tmp"))
        val path = "/sdcard/Documents/spike-grant-$fixture.txt"
        val probe = if (granted) "grep -qx spike-fixture $path && rm -- $path" else "test ! -e $path"
        environment.withShell(listOf("/bin/sh", "-c", "$probe && echo STORAGE_OK")) { lease ->
            lease.command.start(80, 24).use { pty ->
                val output = StringBuilder()
                val bytes = ByteArray(1024)
                val deadline = android.os.SystemClock.elapsedRealtime() + 15000
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    val count = pty.read(bytes)
                    if (count < 0) break
                    if (count > 0) output.append(String(bytes, 0, count, Charsets.UTF_8))
                }
                assertTrue(output.toString(), output.contains("STORAGE_OK"))
            }
        }
    }

    private fun assertFails(action: () -> Unit) = assertTrue(runCatching(action).isFailure)
}
