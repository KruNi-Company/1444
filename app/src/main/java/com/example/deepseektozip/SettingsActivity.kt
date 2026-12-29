package com.example.deepseektozip

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.lifecycleScope
import com.example.deepseektozip.databinding.ActivitySettingsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbarSettings.setNavigationOnClickListener { finish() }

        when (SettingsStore.getThemeMode(this)) {
            "light" -> binding.radioLight.isChecked = true
            "dark" -> binding.radioDark.isChecked = true
            else -> binding.radioSystem.isChecked = true
        }

        binding.radioGroupTheme.setOnCheckedChangeListener { _, checkedId ->
            when (checkedId) {
                R.id.radioLight -> applyTheme("light")
                R.id.radioDark -> applyTheme("dark")
                R.id.radioSystem -> applyTheme("system")
            }
        }

        binding.editTextToken.setText(SettingsStore.getToken(this))
        binding.switchFilterTrees.isChecked = SettingsStore.isFilterTrees(this)
        binding.switchDefaultPrivate.isChecked = SettingsStore.isDefaultPrivate(this)

        binding.buttonSaveToken.setOnClickListener {
            val token = binding.editTextToken.text?.toString()?.trim() ?: ""
            SettingsStore.setToken(this, token)
            binding.textTokenStatus.text = if (token.isBlank()) "Токен очищен" else "Токен сохранён"
            toast("Сохранено")
        }

        binding.buttonClearToken.setOnClickListener {
            SettingsStore.clearToken(this)
            binding.editTextToken.setText("")
            binding.textTokenStatus.text = "Токен удалён"
            toast("Токен удалён")
        }

        binding.buttonTestToken.setOnClickListener {
            val token = binding.editTextToken.text?.toString()?.trim() ?: ""
            if (token.isBlank()) {
                binding.textTokenStatus.text = "Введите токен для проверки"
                return@setOnClickListener
            }
            binding.textTokenStatus.text = "Проверка..."
            lifecycleScope.launch {
                try {
                    val login = withContext(Dispatchers.IO) {
                        GitHubUploader.testToken(token)
                    }
                    binding.textTokenStatus.text = "Токен действителен. Пользователь: $login"
                    SettingsStore.setToken(this@SettingsActivity, token)
                } catch (e: Throwable) {
                    binding.textTokenStatus.text = "Ошибка: ${e.message}"
                }
            }
        }

        binding.switchFilterTrees.setOnCheckedChangeListener { _, checked ->
            SettingsStore.setFilterTrees(this, checked)
        }

        binding.switchDefaultPrivate.setOnCheckedChangeListener { _, checked ->
            SettingsStore.setDefaultPrivate(this, checked)
        }
    }

    private fun applyTheme(mode: String) {
        val current = SettingsStore.getThemeMode(this)
        SettingsStore.setThemeMode(this, mode)
        if (current == mode) return
        val nightMode = when (mode) {
            "light" -> AppCompatDelegate.MODE_NIGHT_NO
            "dark" -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(nightMode)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}