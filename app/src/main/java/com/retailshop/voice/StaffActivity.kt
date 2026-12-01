package com.retailshop.voice

import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.retailshop.voice.data.SessionManager
import com.retailshop.voice.data.ShopRepository
import com.retailshop.voice.data.StaffProfileEntity
import com.retailshop.voice.databinding.ActivityStaffBinding
import com.retailshop.voice.databinding.ItemStaffBinding
import com.retailshop.voice.domain.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class StaffActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStaffBinding
    private lateinit var repository: ShopRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val actor = SessionManager.currentStaff
        if (actor == null || !UserRole.valueOf(actor.role).canManageStaff()) {
            finish()
            return
        }
        binding = ActivityStaffBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repository = ShopRepository(this)
        binding.staffRecycler.layoutManager = LinearLayoutManager(this)

        binding.btnAddStaff.setOnClickListener { showCreateStaffDialog(actor) }
        loadStaff(actor)
    }

    private fun loadStaff(actor: StaffProfileEntity) {
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { repository.getAllStaff() }
            binding.staffRecycler.adapter = StaffAdapter(
                list,
                onResetPin = { target -> showResetPinDialog(actor, target) },
                onToggleActive = { target ->
                    lifecycleScope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            repository.setStaffActive(actor, target.id, !target.isActive)
                        }
                        if (!ok) {
                            Toast.makeText(this@StaffActivity, "Cannot deactivate last active Admin.", Toast.LENGTH_SHORT).show()
                        }
                        loadStaff(actor)
                    }
                }
            )
        }
    }

    private fun showCreateStaffDialog(actor: StaffProfileEntity) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 16, 40, 8)
        }
        val nameInput = EditText(this).apply { hint = "Staff Name" }
        val roleSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@StaffActivity,
                android.R.layout.simple_spinner_dropdown_item,
                UserRole.entries.map { it.displayName }
            )
            setSelection(2) // Default Cashier
        }
        val pinInput = EditText(this).apply {
            hint = "4+ digit PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        layout.addView(nameInput)
        layout.addView(roleSpinner)
        layout.addView(pinInput)

        AlertDialog.Builder(this)
            .setTitle("Create Staff Profile")
            .setView(layout)
            .setPositiveButton("CREATE") { _, _ ->
                val name = nameInput.text.toString().trim()
                val pin = pinInput.text.toString().trim()
                val role = UserRole.entries[roleSpinner.selectedItemPosition]
                if (name.isBlank() || pin.length < 4) {
                    Toast.makeText(this, "Name and 4+ digit PIN required.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { repository.createStaff(actor, name, role, pin) }
                    loadStaff(actor)
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun showResetPinDialog(actor: StaffProfileEntity, target: StaffProfileEntity) {
        val pinInput = EditText(this).apply {
            hint = "New 4+ digit PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle("Reset PIN: ${target.name}")
            .setView(pinInput)
            .setPositiveButton("SAVE") { _, _ ->
                val pin = pinInput.text.toString().trim()
                if (pin.length < 4) {
                    Toast.makeText(this, "PIN must be at least 4 digits.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { repository.resetStaffPin(actor, target.id, pin) }
                    Toast.makeText(this@StaffActivity, "PIN updated.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private class StaffAdapter(
        private val items: List<StaffProfileEntity>,
        private val onResetPin: (StaffProfileEntity) -> Unit,
        private val onToggleActive: (StaffProfileEntity) -> Unit
    ) : RecyclerView.Adapter<StaffAdapter.VH>() {

        class VH(val b: ItemStaffBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemStaffBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val s = items[position]
            holder.b.staffNameRole.text = "${s.name} • ${UserRole.valueOf(s.role).displayName}"
            holder.b.staffStatus.text = if (s.isActive) "Active" else "Deactivated"
            holder.b.btnToggleActive.text = if (s.isActive) "DEACTIVATE" else "ACTIVATE"
            holder.b.btnResetPin.setOnClickListener { onResetPin(s) }
            holder.b.btnToggleActive.setOnClickListener { onToggleActive(s) }
        }
    }
}
