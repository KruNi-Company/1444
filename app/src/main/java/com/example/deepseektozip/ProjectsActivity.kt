package com.example.deepseektozip

import android.content.Intent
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
import com.example.deepseektozip.databinding.ActivityProjectsBinding
import com.example.deepseektozip.databinding.ItemProjectBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class ProjectsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityProjectsBinding
    private val projects = mutableListOf<Project>()
    private lateinit var adapter: ProjectsAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProjectsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        adapter = ProjectsAdapter(
            items = projects,
            onOpen = { openProject(it) },
            onEdit = { editProject(it) },
            onDelete = { deleteProject(it) }
        )
        binding.recyclerProjects.layoutManager = LinearLayoutManager(this)
        binding.recyclerProjects.adapter = adapter

        binding.toolbarProjects.inflateMenu(R.menu.menu_projects)
        binding.toolbarProjects.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_settings) {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            } else false
        }

        binding.fabNewProject.setOnClickListener { createProjectDialog() }
    }

    override fun onResume() {
        super.onResume()
        reloadProjects()
    }

    private fun reloadProjects() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                ProjectStore.loadAll(this@ProjectsActivity).sortedByDescending { it.updatedAt }
            }
            projects.clear()
            projects.addAll(loaded)
            adapter.notifyDataSetChanged()
            binding.textEmpty.visibility = if (projects.isEmpty()) View.VISIBLE else View.GONE
            binding.recyclerProjects.visibility = if (projects.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun openProject(project: Project) {
        val intent = Intent(this, InputActivity::class.java)
        intent.putExtra("project_id", project.id)
        startActivity(intent)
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

    private fun createProjectDialog() {
        val nameInput = styledInput("Имя проекта (репозитория и архива)")
        val privateSwitch = SwitchMaterial(this).apply {
            text = "Приватный репозиторий"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            isChecked = SettingsStore.isDefaultPrivate(this@ProjectsActivity)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 8)
            addView(nameInput)
            addView(privateSwitch)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Новый проект")
            .setView(container)
            .setPositiveButton("Создать") { _, _ ->
                val name = nameInput.text.toString().trim()
                if (name.isEmpty()) {
                    toast("Введите имя проекта")
                    return@setPositiveButton
                }
                val project = Project(
                    id = UUID.randomUUID().toString(),
                    name = name,
                    isPrivate = privateSwitch.isChecked
                )
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        ProjectStore.upsert(this@ProjectsActivity, project)
                    }
                    openProject(project)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun editProject(project: Project) {
        val nameInput = styledInput("Имя проекта").apply {
            setText(project.name)
            setSelection(project.name.length)
        }
        val privateSwitch = SwitchMaterial(this).apply {
            text = "Приватный репозиторий"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            isChecked = project.isPrivate
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 8)
            addView(nameInput)
            addView(privateSwitch)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Редактировать проект")
            .setView(container)
            .setPositiveButton("Сохранить") { _, _ ->
                val newName = nameInput.text.toString().trim()
                if (newName.isEmpty()) {
                    toast("Имя не может быть пустым")
                    return@setPositiveButton
                }
                project.name = newName
                project.isPrivate = privateSwitch.isChecked
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        ProjectStore.updateIndexOnly(this@ProjectsActivity, project)
                    }
                    reloadProjects()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun deleteProject(project: Project) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Удалить проект?")
            .setMessage("«${project.name}» будет удалён безвозвратно.")
            .setPositiveButton("Удалить") { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        ProjectStore.delete(this@ProjectsActivity, project.id)
                    }
                    reloadProjects()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}

class ProjectsAdapter(
    private val items: MutableList<Project>,
    private val onOpen: (Project) -> Unit,
    private val onEdit: (Project) -> Unit,
    private val onDelete: (Project) -> Unit
) : RecyclerView.Adapter<ProjectsAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemProjectBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemProjectBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val p = items[position]
        holder.binding.textProjectName.text = p.name
        holder.binding.textPrivacyBadge.text = if (p.isPrivate) "PRIVATE" else "PUBLIC"

        val date = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(p.updatedAt))
        holder.binding.textProjectMeta.text =
            "Файлов: ${p.fileCount} • Обновлён: $date" + (p.repoUrl?.let { "\n$it" } ?: "")

        holder.binding.root.setOnClickListener { onOpen(p) }
        holder.binding.buttonEditProject.setOnClickListener { onEdit(p) }
        holder.binding.buttonDeleteProject.setOnClickListener { onDelete(p) }
    }

    override fun getItemCount() = items.size
}