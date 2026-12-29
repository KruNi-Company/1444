package com.example.deepseektozip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.deepseektozip.databinding.ActivityExportBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ExportActivity : AppCompatActivity() {

    private lateinit var binding: ActivityExportBinding
    private var project: Project? = null
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityExportBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val projectId = intent.getStringExtra("project_id") ?: run {
            toast("Проект не найден")
            finish()
            return
        }

        binding.toolbarExport.setNavigationOnClickListener { finish() }
        binding.toolbarExport.inflateMenu(R.menu.menu_export)
        binding.toolbarExport.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_home) {
                val homeIntent = Intent(this, ProjectsActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                startActivity(homeIntent)
                finish()
                true
            } else false
        }

        binding.editProjectName.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveMetaAsync()
        }
        binding.switchPrivate.setOnCheckedChangeListener { _, _ -> saveMetaAsync() }

        binding.buttonSaveZip.setOnClickListener { saveZip() }
        binding.buttonUpload.setOnClickListener { uploadToGitHub() }

        binding.buttonCopyResult.setOnClickListener {
            val text = binding.textResult.text.toString()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Result", text))
            toast("Скопировано")
        }

        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                ProjectStore.getById(this@ExportActivity, projectId)
            }
            if (loaded == null) {
                toast("Проект не найден")
                finish()
                return@launch
            }
            project = loaded
            binding.editProjectName.setText(loaded.name)
            binding.switchPrivate.isChecked = loaded.isPrivate
            updateSummary()
        }
    }

    override fun onResume() {
        super.onResume()
        updateSummary()
    }

    private fun updateSummary() {
        val p = project ?: return
        val totalChars = p.files.sumOf { it.content.length }
        val tokenSet = SettingsStore.getToken(this).isNotBlank()
        binding.textSummary.text = buildString {
            append("Файлов: ${p.files.size} • Символов: $totalChars\n")
            append("GitHub-токен: ${if (tokenSet) "сохранён" else "не задан"}")
            if (!p.repoUrl.isNullOrBlank()) {
                append("\nРепозиторий: ${p.repoUrl}")
            }
        }
    }

    private fun saveMetaAsync() {
        val p = project ?: return
        val newName = binding.editProjectName.text.toString().trim()
        if (newName.isNotEmpty()) p.name = newName
        p.isPrivate = binding.switchPrivate.isChecked
        updateSummary()
        ioScope.launch {
            ProjectStore.updateIndexOnly(applicationContext, p)
        }
    }

    private fun saveZip() {
        saveMetaAsync()
        val p = project ?: return
        if (p.files.isEmpty()) {
            toast("Нет файлов для архивации")
            return
        }

        lifecycleScope.launch {
            binding.progressBar.visibility = View.VISIBLE
            hideResult()
            try {
                val path = withContext(Dispatchers.IO) {
                    val zipFile = ZipBuilder.buildZip(
                        this@ExportActivity,
                        p.name,
                        p.files
                    )
                    ZipBuilder.saveToDownloads(this@ExportActivity, zipFile)
                }
                showResult("Архив сохранён:\n$path")
            } catch (e: Throwable) {
                showResult("Ошибка сохранения архива:\n${e.message}")
            } finally {
                binding.progressBar.visibility = View.GONE
            }
        }
    }

    private fun uploadToGitHub() {
        saveMetaAsync()
        val p = project ?: return
        if (p.files.isEmpty()) {
            toast("Нет файлов для загрузки")
            return
        }

        val token = SettingsStore.getToken(this)
        if (token.isBlank()) {
            showResult("GitHub-токен не задан.\nОткройте настройки на главном экране и сохраните токен.")
            return
        }

        val repoName = GitHubUploader.sanitizeRepoName(p.name)
        if (repoName.isBlank()) {
            toast("Введите имя проекта")
            return
        }

        lifecycleScope.launch {
            binding.progressBar.visibility = View.VISIBLE
            hideResult()
            try {
                val url = withContext(Dispatchers.IO) {
                    GitHubUploader.upload(token, repoName, p.isPrivate, p.files)
                }
                p.repoUrl = url
                withContext(Dispatchers.IO) {
                    ProjectStore.updateIndexOnly(this@ExportActivity, p)
                }
                updateSummary()
                showResult("Успешно загружено:\n$url")
            } catch (e: Throwable) {
                showResult("Ошибка загрузки на GitHub:\n${e.message}")
            } finally {
                binding.progressBar.visibility = View.GONE
            }
        }
    }

    private fun showResult(text: String) {
        binding.cardResult.visibility = View.VISIBLE
        binding.textResult.text = text
    }

    private fun hideResult() {
        binding.cardResult.visibility = View.GONE
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}