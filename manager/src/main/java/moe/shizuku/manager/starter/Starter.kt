package moe.shizuku.manager.starter

import android.content.Context
import android.os.Build
import android.os.UserManager
import android.system.ErrnoException
import android.system.Os
import moe.shizuku.manager.R
import moe.shizuku.manager.ktx.createDeviceProtectedStorageContextCompat
import moe.shizuku.manager.ktx.logd
import moe.shizuku.manager.ktx.loge
import java.io.*
import java.security.MessageDigest
import java.util.zip.ZipFile

object Starter {

    private var commandInternal = arrayOfNulls<String>(2)

    val dataCommand get() = commandInternal[0]!!

    val sdcardCommand get() = commandInternal[1]!!

    val adbCommand: String
        get() = "adb shell $sdcardCommand"

    @Synchronized
    fun writeSdcardFiles(context: Context) {
        if (commandInternal[1] != null && verifySdcardFiles(context)) {
            logd("already written")
            return
        }

        val um = context.getSystemService(UserManager::class.java)!!
        val unlocked = Build.VERSION.SDK_INT < 24 || um.isUserUnlocked
        if (!unlocked) {
            throw IllegalStateException("User is locked")
        }

        val filesDir = context.getExternalFilesDir(null) ?: throw IOException("getExternalFilesDir() returns null")
        val dir = filesDir.parentFile ?: throw IOException("$filesDir parentFile returns null")
        val starter = copyStarter(context, File(dir, "starter"))
        val sh = writeScript(context, File(dir, "start.sh"), starter)
        commandInternal[1] = "sh $sh"
        logd(commandInternal[1]!!)
    }

    /**
     * Make sure starter/start.sh on shared storage are exactly what was extracted from the APK.
     * Rewrites them when they are missing or modified, and returns false if verification still fails.
     */
    @Synchronized
    fun ensureSdcardFiles(context: Context): Boolean {
        if (!verifySdcardFiles(context)) {
            return try {
                writeSdcardFiles(context)
                verifySdcardFiles(context)
            } catch (e: Throwable) {
                loge("write sdcard files", e)
                false
            }
        }
        if (commandInternal[1] == null) {
            val dir = context.getExternalFilesDir(null)?.parentFile ?: return false
            commandInternal[1] = "sh ${File(dir, "start.sh").absolutePath}"
        }
        return true
    }

    @Synchronized
    fun verifySdcardFiles(context: Context): Boolean {
        return try {
            val filesDir = context.getExternalFilesDir(null) ?: return false
            val dir = filesDir.parentFile ?: return false
            val starterFile = File(dir, "starter")
            val scriptFile = File(dir, "start.sh")
            if (!starterFile.isFile || !scriptFile.isFile) return false

            val expectedStarter = readStarterBytes(context) ?: return false
            val expectedScript = buildScript(context, starterFile.absolutePath).toByteArray()

            sha256(starterFile.readBytes()) == sha256(expectedStarter) &&
                sha256(scriptFile.readBytes()) == sha256(expectedScript)
        } catch (e: Throwable) {
            loge("verify sdcard files", e)
            false
        }
    }

    fun writeDataFiles(context: Context, permission: Boolean = false) {
        if (commandInternal[0] != null && !permission) {
            logd("already written")
            return
        }

        val dir = context.createDeviceProtectedStorageContextCompat().filesDir?.parentFile ?: return

        if (permission) {
            try {
                Os.chmod(dir.absolutePath, 457 /* 0711 */)
            } catch (e: ErrnoException) {
                e.printStackTrace()
            }
        }

        try {
            val starter = copyStarter(context, File(dir, "starter"))
            val sh = writeScript(context, File(dir, "start.sh"), starter)
            commandInternal[0] = "sh $sh --apk=${context.applicationInfo.sourceDir}"
            logd(commandInternal[0]!!)

            if (permission) {
                try {
                    Os.chmod(starter, 420 /* 0644 */)
                } catch (e: ErrnoException) {
                    e.printStackTrace()
                }
                try {
                    Os.chmod(sh, 420 /* 0644 */)
                } catch (e: ErrnoException) {
                    e.printStackTrace()
                }
            }
        } catch (e: IOException) {
            loge("write files", e)
        }
    }

    private fun readStarterBytes(context: Context): ByteArray? {
        val so = "lib/${Build.SUPPORTED_ABIS[0]}/libshizuku.so"
        val apk = ZipFile(context.applicationInfo.sourceDir)
        return apk.use { zip ->
            val entry = zip.getEntry(so) ?: return@use null
            zip.getInputStream(entry).use { it.readBytes() }
        }
    }

    private fun copyStarter(context: Context, out: File): String {
        val bytes = readStarterBytes(context) ?: throw IOException("libshizuku.so not found in APK")
        FileOutputStream(out).use { fos ->
            fos.write(bytes)
        }
        return out.absolutePath
    }

    private fun buildScript(context: Context, starter: String): String {
        val reader = BufferedReader(InputStreamReader(context.resources.openRawResource(R.raw.start)))
        reader.use {
            val lines = ArrayList<String>()
            while (true) {
                val line = it.readLine() ?: break
                lines.add(line.replace("%%%STARTER_PATH%%%", starter))
            }
            return if (lines.isEmpty()) "" else lines.joinToString("\n") + "\n"
        }
    }

    private fun writeScript(context: Context, out: File, starter: String): String {
        if (!out.exists()) {
            out.createNewFile()
        }
        PrintWriter(FileWriter(out)).use { os ->
            os.print(buildScript(context, starter))
        }
        return out.absolutePath
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
