package com.example.deepseektozip

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.deepseektozip.databinding.ActivityFilesBinding
import com.example.deepseektozip.databinding.ItemFileBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FilesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFilesBinding
    private var project: Project? = null
    private val files = mutableListOf<ParsedFile>()
    private lateinit var adapter: FilesAdapter
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFilesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val projectId = intent.getStringExtra("project_id") ?: run {
            toast("Проект не найден")
            finish()
            return
        }

        binding.toolbarFiles.setNavigationOnClickListener { finish() }
        binding.fabAddFile.setOnClickListener { addManualFileDialog() }
        binding.fabNext.setOnClickListener {
            persistAsync()
            val intent = Intent(this, ExportActivity::class.java)
            intent.putExtra("project_id", projectId)
            startActivity(intent)
        }

        adapter = FilesAdapter(
            items = files,
            onOpenEditor = { pos -> openEditorDialog(pos) },
            onEditPath = { pos -> editPathDialog(pos) },
            onDelete = { pos -> deleteFile(pos) }
        )
        binding.recyclerFiles.layoutManager = LinearLayoutManager(this)
        binding.recyclerFiles.adapter = adapter

        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                ProjectStore.getById(this@FilesActivity, projectId)
            }
            if (loaded == null) {
                toast("Проект не найден")
                finish()
                return@launch
            }
            project = loaded
            binding.toolbarFiles.title = loaded.name
            files.clear()
            files.addAll(loaded.files)
            updateUi()
        }
    }

    override fun onPause() {
        super.onPause()
        persistAsync()
    }

    private fun persistAsync() {
        val p = project ?: return
        val snapshot = files.toList()
        ioScope.launch {
            p.files = snapshot
            p.fileCount = snapshot.size
            ProjectStore.upsert(applicationContext, p)
        }
    }

    private fun updateUi() {
        val p = project ?: return
        binding.textFilesSubtitle.text =
            "Проект: ${p.name} • Найдено файлов: ${files.size}"
        binding.textEmpty.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        binding.recyclerFiles.visibility = if (files.isEmpty()) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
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

    private fun openEditorDialog(position: Int) {
        if (position !in files.indices) return
        val file = files[position]

        val pathInput = styledInput("Путь файла").apply {
            setText(file.path)
            setSelection(file.path.length)
        }
        val contentInput = styledInput("Содержимое файла").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 8
            maxLines = 14
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setText(file.content)
            setSelection(0)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 8)
            addView(pathInput)
            addView(contentInput)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Редактировать файл")
            .setView(container)
            .setPositiveButton("Сохранить") { _, _ ->
                val newPath = MarkdownParser().sanitizePath(pathInput.text.toString())
                files[position] = file.copy(
                    path = newPath,
                    content = contentInput.text.toString()
                )
                updateUi()
                persistAsync()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun editPathDialog(position: Int) {
        val file = files[position]
        val input = styledInput("Путь файла").apply {
            setText(file.path)
            setSelection(file.path.length)
        }
        val container = LinearLayout(this).apply {
            setPadding(48, 16, 48, 8)
            addView(input)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Изменить путь файла")
            .setView(container)
            .setPositiveButton("Сохранить") { _, _ ->
                val newPath = MarkdownParser().sanitizePath(input.text.toString())
                files[position] = file.copy(path = newPath)
                updateUi()
                persistAsync()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun deleteFile(position: Int) {
        if (position !in files.indices) return
        val file = files[position]
        MaterialAlertDialogBuilder(this)
            .setTitle("Удалить файл?")
            .setMessage("${file.path} будет удалён из проекта.")
            .setPositiveButton("Удалить") { _, _ ->
                files.removeAt(position)
                updateUi()
                persistAsync()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun addManualFileDialog() {
        val pathInput = styledInput("Путь, например .gitignore или src/note.txt")
        val contentInput = styledInput("Содержимое файла").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 8)
            addView(pathInput)
            addView(contentInput)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Добавить файл вручную")
            .setView(container)
            .setPositiveButton("Добавить") { _, _ ->
                val rawPath = pathInput.text.toString().trim()
                if (rawPath.isEmpty()) {
                    toast("Укажите путь")
                    return@setPositiveButton
                }
                val safePath = MarkdownParser().sanitizePath(rawPath)
                val content = contentInput.text.toString()
                files.add(ParsedFile(safePath, content, ""))
                updateUi()
                persistAsync()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}

class FilesAdapter(
    private val items: MutableList<ParsedFile>,
    private val onOpenEditor: (Int) -> Unit,
    private val onEditPath: (Int) -> Unit,
    private val onDelete: (Int) -> Unit
) : RecyclerView.Adapter<FilesAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemFileBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemFileBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val file = items[position]
        holder.binding.textPath.text = file.path
        val lines = file.content.lines().size
        holder.binding.textMeta.text =
            "${file.language.ifBlank { "text" }} • ${file.content.length} симв. • $lines стр."

        holder.binding.root.setOnClickListener { onOpenEditor(position) }
        holder.binding.buttonEditFile.setOnClickListener { onEditPath(position) }
        holder.binding.buttonDeleteFile.setOnClickListener { onDelete(position) }
    }

    override fun getItemCount() = items.size
}