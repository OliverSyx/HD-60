package com.example.hd60

import android.content.Context
import java.io.File

/** Menyalin model dari assets ke filesDir (ncnn membaca model dari path file). */
object ModelInstaller {
    const val RIFE_MODEL = "rife-v4.6"
    const val ESR_MODEL = "realesr-animevideov3"
    const val ESR_SCALE = 2

    fun install(context: Context): File {
        val root = File(context.filesDir, "models")
        copyDir(context, "models", root)
        return root
    }

    fun rifeDir(root: File) = File(root, RIFE_MODEL).absolutePath
    fun esrParam(root: File) = File(root, "$ESR_MODEL/$ESR_MODEL-x$ESR_SCALE.param").absolutePath
    fun esrBin(root: File) = File(root, "$ESR_MODEL/$ESR_MODEL-x$ESR_SCALE.bin").absolutePath

    private fun copyDir(context: Context, assetPath: String, dest: File) {
        val children = context.assets.list(assetPath) ?: emptyArray()
        if (children.isEmpty()) {
            // berkas
            if (dest.exists() && dest.length() > 0) return
            dest.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                dest.outputStream().use { input.copyTo(it) }
            }
            return
        }
        dest.mkdirs()
        for (name in children) copyDir(context, "$assetPath/$name", File(dest, name))
    }
}
