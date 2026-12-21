package com.retailshop.voice

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.retailshop.voice.data.ProductEntity
import com.retailshop.voice.data.SessionManager
import com.retailshop.voice.data.ShopRepository
import com.retailshop.voice.data.StaffProfileEntity
import com.retailshop.voice.databinding.ActivityProductsBinding
import com.retailshop.voice.databinding.ItemProductBinding
import com.retailshop.voice.domain.CsvUtils
import com.retailshop.voice.domain.MoneyFormat
import com.retailshop.voice.domain.PackagingConverter
import com.retailshop.voice.domain.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ProductCatalogActivity : AppCompatActivity() {

    private lateinit var binding: ActivityProductsBinding
    private lateinit var repository: ShopRepository
    private var allRows: List<Pair<ProductEntity, Double>> = emptyList()
    private var filterMode = "ALL"

    private val exportCatalogLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            lifecycleScope.launch {
                val csv = withContext(Dispatchers.IO) { buildCatalogCsv() }
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray()) }
                }
                Toast.makeText(this@ProductCatalogActivity, "Catalog CSV exported.", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val actor = SessionManager.currentStaff
        if (actor == null || !UserRole.valueOf(actor.role).canManageSkusAndSuppliers()) {
            finish()
            return
        }
        binding = ActivityProductsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repository = ShopRepository(this)
        binding.productsRecycler.layoutManager = LinearLayoutManager(this)

        binding.btnFilterAllSkus.setOnClickListener { filterMode = "ALL"; filterAndShow(actor, binding.searchProductInput.text.toString()) }
        binding.btnFilterConvertedSkus.setOnClickListener { filterMode = "CONVERTED"; filterAndShow(actor, binding.searchProductInput.text.toString()) }
        binding.btnFilterSingleSkus.setOnClickListener { filterMode = "SINGLE"; filterAndShow(actor, binding.searchProductInput.text.toString()) }

        binding.btnAddProduct.setOnClickListener { showProductDialog(actor, null) }
        binding.btnExportPendingSkus.setOnClickListener { exportCatalogLauncher.launch("Products_Catalog_Export.csv") }

        binding.searchProductInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                filterAndShow(actor, s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        loadProducts(actor)
    }

    private fun loadProducts(actor: StaffProfileEntity) {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                repository.getAllProducts().map { p -> p to repository.getStockOnHand(p) }
            }
            allRows = loaded
            filterAndShow(actor, binding.searchProductInput.text.toString())
        }
    }

    private fun filterAndShow(actor: StaffProfileEntity, query: String) {
        val q = query.trim().lowercase()
        val byMode = when (filterMode) {
            "CONVERTED" -> allRows.filter { (p, _) -> PackagingConverter.describeConversion(p.toDomain()).hasPackOrLinkConversion }
            "SINGLE" -> allRows.filter { (p, _) -> !PackagingConverter.describeConversion(p.toDomain()).hasPackOrLinkConversion }
            else -> allRows
        }
        val filtered = if (q.isBlank()) byMode else byMode.filter { (p, _) ->
            p.sku.lowercase().contains(q) || p.name.lowercase().contains(q) || p.brand.lowercase().contains(q)
        }
        binding.productHeader.text = "Product Master ($filterMode: ${filtered.size} / ${allRows.size} SKUs)"
        binding.productsRecycler.adapter = ProductAdapter(filtered) { entity ->
            showProductDialog(actor, entity)
        }
    }

    private fun showProductDialog(actor: StaffProfileEntity, existing: ProductEntity?) {
        val isNew = existing == null
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 12, 36, 8)
        }
        fun field(hintText: String, value: String) = EditText(this).apply {
            hint = hintText
            setText(value)
            layout.addView(this)
        }

        val skuIn = field("SKU (e.g., DW091)", existing?.sku.orEmpty()).apply { isEnabled = isNew }
        val nameIn = field("Product Name", existing?.name.orEmpty())
        val catIn = field("Category", existing?.category ?: "Drinks & Water")
        val brandIn = field("Brand", existing?.brand.orEmpty())
        val sizeIn = field("Size (e.g., 75cl)", existing?.size.orEmpty())
        val saleUnitIn = field("Sale Unit (e.g., Unit, Pack, Bag)", existing?.saleUnit ?: "Unit")
        val costIn = field("Unit Cost (₦)", existing?.unitCost?.toString().orEmpty())
        val sellIn = field("Selling Price (₦)", existing?.sellPrice?.toString().orEmpty())
        val baseUnitIn = field("Base Stock Unit (e.g., Bottle, Stick)", existing?.baseStockUnit ?: "Unit")
        val packIn = field("Units per Pack/Carton", existing?.unitsPerPack?.toString() ?: "1")
        val parentIn = field("Parent / Linked SKU (leave blank if self)", existing?.parentSku.orEmpty())
        val openQtyIn = field("Opening Stock Qty", existing?.openingQty?.toString() ?: "0")
        val reorderIn = field("Reorder Level", existing?.reorderLevel?.toString() ?: "0")
        val aliasIn = field("Aliases (separated by |)", existing?.aliasesJoined.orEmpty())

        AlertDialog.Builder(this)
            .setTitle(if (isNew) "Add Permanent SKU" else "Edit ${existing?.sku}")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("SAVE") { _, _ ->
                val sku = skuIn.text.toString().trim().uppercase()
                val name = nameIn.text.toString().trim()
                if (sku.isBlank() || name.isBlank()) {
                    Toast.makeText(this, "SKU and Product Name are required.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val entity = ProductEntity(
                    sku = sku,
                    name = name,
                    category = catIn.text.toString().trim(),
                    subcategory = existing?.subcategory.orEmpty(),
                    brand = brandIn.text.toString().trim(),
                    size = sizeIn.text.toString().trim(),
                    saleUnit = saleUnitIn.text.toString().trim().ifBlank { "Unit" },
                    unitCost = costIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0,
                    sellPrice = sellIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0,
                    baseStockUnit = baseUnitIn.text.toString().trim().ifBlank { "Unit" },
                    unitsPerPack = packIn.text.toString().replace(",", "").toDoubleOrNull()?.takeIf { it > 0 } ?: 1.0,
                    parentSku = parentIn.text.toString().trim().uppercase().ifBlank { sku },
                    aliasesJoined = aliasIn.text.toString().trim(),
                    openingQty = openQtyIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0,
                    reorderLevel = reorderIn.text.toString().replace(",", "").toDoubleOrNull() ?: 0.0,
                    isActive = true,
                    isPendingApproval = false
                )
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { repository.saveProduct(actor, entity, isNew) }
                    loadProducts(actor)
                }
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private suspend fun buildCatalogCsv(): String {
        val header = listOf(
            "sku", "name", "category", "subcategory", "brand", "size", "saleUnit",
            "unitCost", "sellPrice", "baseStockUnit", "unitsPerPack", "parentSku",
            "openingQty", "reorderLevel", "aliases"
        )
        val rows = mutableListOf(CsvUtils.toCsvRow(header))
        for (p in repository.getAllProducts()) {
            rows.add(
                CsvUtils.toCsvRow(
                    listOf(
                        p.sku, p.name, p.category, p.subcategory, p.brand, p.size, p.saleUnit,
                        MoneyFormat.format(p.unitCost), MoneyFormat.format(p.sellPrice),
                        p.baseStockUnit, MoneyFormat.format(p.unitsPerPack), p.parentSku,
                        MoneyFormat.format(p.openingQty), MoneyFormat.format(p.reorderLevel), p.aliasesJoined
                    )
                )
            )
        }
        return rows.joinToString("\n") + "\n"
    }

    private class ProductAdapter(
        private val items: List<Pair<ProductEntity, Double>>,
        private val onEdit: (ProductEntity) -> Unit
    ) : RecyclerView.Adapter<ProductAdapter.VH>() {

        class VH(val b: ItemProductBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemProductBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val (p, stock) = items[position]
            val conv = PackagingConverter.describeConversion(p.toDomain())
            holder.b.prodTitle.text = "${p.sku} • ${p.name} ${p.size}".trim()
            holder.b.prodMeta.text = "Cost: ₦${MoneyFormat.format(p.unitCost)} | Sell: ₦${MoneyFormat.format(p.sellPrice)} | ${conv.summaryText}"
            holder.b.prodStock.text = "Stock: ${MoneyFormat.format(stock)} ${p.baseStockUnit} (Group: ${p.parentSku.ifBlank { p.sku }})"
            holder.b.btnEditProduct.setOnClickListener { onEdit(p) }
        }
    }
}
