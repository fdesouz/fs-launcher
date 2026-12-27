package com.fabio.carlauncher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/** Tela sem interface: abre o seletor de imagens, guarda a escolhida como icone e volta ao launcher. */
class LauncherIconPickActivity : Activity() {
    companion object {
        const val EXTRA_KEY = "icon_key"
        private const val REQ = 801
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        if (intent.getStringExtra(EXTRA_KEY).isNullOrEmpty()) { finish(); return }
        try {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE) },
                REQ
            )
        } catch (_: Exception) {
            Toast.makeText(this, "Seletor de imagens indisponível nesta central.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        val key = intent.getStringExtra(EXTRA_KEY)
        if (requestCode != REQ || resultCode != RESULT_OK || uri == null || key.isNullOrEmpty()) { finish(); return }
        Thread {
            try {
                LauncherIcons.importImage(this, key, uri)
                runOnUiThread { Toast.makeText(this, "Ícone salvo.", Toast.LENGTH_SHORT).show(); finish() }
            } catch (e: Throwable) {
                runOnUiThread { Toast.makeText(this, "Não foi possível usar a imagem: " + e.message, Toast.LENGTH_LONG).show(); finish() }
            }
        }.start()
    }
}
