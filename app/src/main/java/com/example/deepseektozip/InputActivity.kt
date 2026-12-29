package com.example.deepseektozip

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.deepseektozip.databinding.ActivityInputBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class InputActivity : AppCompatActivity() {

    private lateinit var binding: ActivityInputBinding
    private var project: Project? = null
    private var projectId: String = ""
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val pickFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) importFromUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityInputBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.editTextResponse.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        binding.editTextResponse.setHorizontallyScrolling(false)

        projectId = intent.getStringExtra("project_id") ?: run {
            toast("Проект не найден")
            finish()
            return
        }

        binding.toolbarInput.setNavigationOnClickListener { finish() }
        binding.buttonPaste.setOnClickListener { showPasteMenu() }
        binding.buttonClear.setOnClickListener { binding.editTextResponse.setText("") }
        binding.buttonNext.setOnClickListener { processAndNext() }

        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                ProjectStore.getById(this@InputActivity, projectId)
            }
            if (loaded == null) {
                toast("Проект не найден")
                finish()
                return@launch
            }
            project = loaded
            binding.toolbarInput.title = loaded.name
            binding.editTextResponse.setText(loaded.rawText)
            binding.editTextResponse.setSelection(loaded.rawText.length)
        }
    }

    private fun styledInput(hintText: String): EditText {
        return EditText(this).apply {
            hint = hintText
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setBackgroundResource(R.drawable.bg_input)
            setPadding(30, 22, 30, 22)
        }
    }

    private fun showPasteMenu() {
        val popup = PopupMenu(this, binding.buttonPaste)
        popup.menuInflater.inflate(R.menu.menu_input_paste, popup.menu)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_paste_clipboard -> {
                    pasteFromClipboard()
                    true
                }
                R.id.action_paste_file -> {
                    pickFileLauncher.launch(
                        arrayOf("text/*", "application/json", "application/xml", "application/octet-stream")
                    )
                    true
                }
                R.id.action_paste_url -> {
                    showUrlDialog()
                    true
                }
                R.id.action_paste_multi_url -> {
                    showMultiUrlDialog()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun pasteFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        if (clip != null && clip.itemCount > 0) {
            val text = clip.getItemAt(0).text?.toString() ?: ""
            applyImportedText(text, "буфера обмена")
        } else {
            toast("Буфер обмена пуст")
        }
    }

    private fun showUrlDialog() {
        val input = styledInput("https://chat.deepseek.com/share/... или прямая ссылка").apply {
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val container = LinearLayout(this).apply {
            setPadding(48, 16, 48, 8)
            addView(input)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Импорт текста по ссылке")
            .setView(container)
            .setPositiveButton("Загрузить") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isEmpty()) {
                    toast("Введите URL")
                    return@setPositiveButton
                }
                importFromUrl(url)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showMultiUrlDialog() {
        val urlsInput = styledInput("Ссылки, по одной на строку").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5
            maxLines = 10
            gravity = Gravity.TOP or Gravity.START
            textSize = 13f
        }
        val replaceSwitch = SwitchMaterial(this).apply {
            text = "Заменить текущий текст"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            isChecked = false
        }
        val hint = TextView(this).apply {
            text = "Если поле уже содержит текст, новые части по умолчанию добавляются в конец в порядке ссылок."
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 12f
            setPadding(0, 8, 0, 4)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 8)
            addView(urlsInput)
            addView(replaceSwitch)
            addView(hint)
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Импорт нескольких ссылок")
            .setView(container)
            .setPositiveButton("Загрузить", null)
            .setNegativeButton("Отмена", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val urls = urlsInput.text.toString()
                    .lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                if (urls.isEmpty()) {
                    toast("Введите хотя бы одну ссылку")
                    return@setOnClickListener
                }
                dialog.dismiss()
                importFromUrls(urls, replaceSwitch.isChecked)
            }
        }
        dialog.show()
    }

    private fun importFromUri(uri: Uri) {
        lifecycleScope.launch {
            binding.progressImport.visibility = View.VISIBLE
            try {
                val text = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: throw RuntimeException("Не удалось открыть файл")
                }
                applyImportedText(text, "файла")
            } catch (e: Throwable) {
                toast("Ошибка чтения файла: ${e.message}")
            } finally {
                binding.progressImport.visibility = View.GONE
            }
        }
    }

    private fun importFromUrl(url: String) {
        lifecycleScope.launch {
            binding.progressImport.visibility = View.VISIBLE
            try {
                val text = withContext(Dispatchers.IO) {
                    NetworkHelper.fetchTextFromUrl(url)
                }
                applyImportedText(text, "ссылки")
            } catch (e: Throwable) {
                toast("Ошибка загрузки: ${e.message}")
            } finally {
                binding.progressImport.visibility = View.GONE
            }
        }
    }

    private fun importFromUrls(urls: List<String>, replaceCurrent: Boolean) {
        val progress = MaterialAlertDialogBuilder(this)
            .setTitle("Загрузка")
            .setMessage("Подготовка...")
            .setCancelable(false)
            .create()
        progress.show()

        lifecycleScope.launch {
            val successes = mutableListOf<String>()
            val failures = mutableListOf<Pair<String, String>>()

            for ((index, url) in urls.withIndex()) {
                withContext(Dispatchers.Main) {
                    if (progress.isShowing) {
                        progress.setMessage("Загрузка ${index + 1} из ${urls.size}...\n$url")
                    }
                }
                try {
                    val text = withContext(Dispatchers.IO) {
                        NetworkHelper.fetchTextFromUrl(url)
                    }
                    if (text.isNotBlank()) {
                        successes.add(text.trim())
                    } else {
                        failures.add(url to "пустой ответ")
                    }
                } catch (e: Throwable) {
                    failures.add(url to (e.message ?: e.javaClass.simpleName))
                }
            }

            withContext(Dispatchers.Main) {
                if (progress.isShowing) progress.dismiss()

                if (successes.isEmpty()) {
                    showFailures(failures)
                    return@withContext
                }

                val combined = successes.joinToString("\n\n")
                val current = binding.editTextResponse.text?.toString() ?: ""

                if (replaceCurrent || current.isBlank()) {
                    binding.editTextResponse.setText(combined)
                    binding.editTextResponse.setSelection(combined.length)
                } else {
                    val merged = current.trimEnd() + "\n\n" + combined
                    binding.editTextResponse.setText(merged)
                    binding.editTextResponse.setSelection(merged.length)
                }

                toast("Загружено частей: ${successes.size} из ${urls.size}")
                if (failures.isNotEmpty()) {
                    showFailures(failures)
                }
            }
        }
    }

    private fun showFailures(failures: List<Pair<String, String>>) {
        if (failures.isEmpty()) return
        val msg = failures.joinToString("\n\n") { (url, err) -> "$url\n→ $err" }
        MaterialAlertDialogBuilder(this)
            .setTitle("Не удалось загрузить (${failures.size})")
            .setMessage(msg)
            .setPositiveButton("Ок", null)
            .show()
    }

    private fun applyImportedText(text: String, source: String) {
        val current = binding.editTextResponse.text?.toString() ?: ""
        if (current.isBlank()) {
            binding.editTextResponse.setText(text)
            binding.editTextResponse.setSelection(text.length)
            toast("Текст загружен из $source")
            return
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Поле уже содержит текст")
            .setMessage("Что сделать с текстом из $source?")
            .setPositiveButton("Добавить в конец") { _, _ ->
                val merged = current.trimEnd() + "\n\n" + text
                binding.editTextResponse.setText(merged)
                binding.editTextResponse.setSelection(merged.length)
                toast("Текст добавлен в конец")
            }
            .setNeutralButton("Заменить") { _, _ ->
                binding.editTextResponse.setText(text)
                binding.editTextResponse.setSelection(text.length)
                toast("Текст заменён")
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun processAndNext() {
        val text = binding.editTextResponse.text?.toString() ?: ""
        if (text.isBlank()) {
            toast("Вставьте текст ответа")
            return
        }
        val p = project ?: return

        lifecycleScope.launch {
            binding.progressImport.visibility = View.VISIBLE
            try {
                val filterTrees = SettingsStore.isFilterTrees(this@InputActivity)
                val files = withContext(Dispatchers.Default) {
                    MarkdownParser().parse(text, filterTrees)
                }
                withContext(Dispatchers.IO) {
                    p.rawText = text
                    p.files = files
                    p.fileCount = files.size
                    ProjectStore.upsert(this@InputActivity, p)
                }
                val intent = Intent(this@InputActivity, FilesActivity::class.java)
                intent.putExtra("project_id", p.id)
                startActivity(intent)
            } catch (e: Throwable) {
                toast("Ошибка разбора: ${e.message}")
            } finally {
                binding.progressImport.visibility = View.GONE
            }
        }
    }

    override fun onPause() {
        super.onPause()
        val text = binding.editTextResponse.text?.toString() ?: return
        val id = projectId
        if (id.isNotBlank()) {
            ioScope.launch {
                val p = ProjectStore.getById(applicationContext, id) ?: return@launch
                p.rawText = text
                ProjectStore.upsert(applicationContext, p)
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
