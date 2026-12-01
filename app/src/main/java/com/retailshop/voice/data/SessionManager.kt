package com.retailshop.voice.data

object SessionManager {
    @Volatile
    var currentStaff: StaffProfileEntity? = null
}
```

And in `app/src/main/java/com/retailshop/voice/data/ShopRepository.kt`, update `saveTransaction(...)` (and add `import com.retailshop.voice.domain.ApprovalPolicy` at the top) so it accepts an optional `overrideApprover: StaffProfileEntity? = null` and `expectedNormalTotal: Double = 0.0`, using `ApprovalPolicy.evaluate(...)`:

```kotlin
    suspend fun saveTransaction(
        actor: StaffProfileEntity,
        req: NewTransactionRequest,
        expectedNormalTotal: Double = req.totalAmount + req.discountAmount,
        overrideApprover: StaffProfileEntity? = null,
        forceDuplicate: Boolean = false
    ): SaveTxResult = db.withTransaction {
        val actorRole = UserRole.valueOf(actor.role)
        val decision = ApprovalPolicy.evaluate(
            actorRole = actorRole,
            commandType = req.commandType,
            posType = req.posType,
            paymentChannel = req.paymentChannel,
            expectedNormalTotal = expectedNormalTotal,
            discountAmount = req.discountAmount
        )
        require(decision.allowedForActor) { decision.reason }

        val linesSummary = if (req.lines.isNotEmpty()) {
            req.lines.joinToString(";") { "${it.sku}:${it.quantity}:${it.unitPriceOrCost}:${it.lineTotal}" }
        } else {
            "${req.description}:${req.totalAmount}"
        }

        val hash = SecurityUtils.buildTransactionFingerprint(
            date = req.date,
            commandType = req.commandType,
            paymentMethod = req.paymentMethod,
            account = req.accountProvider,
            reference = req.counterpartyRef,
            posType = req.posType,
            principal = MoneyFormat.format(req.principalAmount),
            fee = MoneyFormat.format(req.feeCharged),
            linesSummary = linesSummary
        )

        if (!forceDuplicate) {
            val fiveMinutesAgo = System.currentTimeMillis() - 5 * 60 * 1000L
            val existing = db.transactionDao().findRecentDuplicate(hash, fiveMinutesAgo)
            if (existing != null) {
                return@withTransaction SaveTxResult.DuplicateBlocked(existing.id)
            }
        }

        val hasValidOverride = overrideApprover != null &&
            UserRole.valueOf(overrideApprover.role).canApproveOrRefund()

        val initialStatus = if (decision.requiresSupervisorApproval && !hasValidOverride) {
            WorkflowStatus.PENDING
        } else {
            WorkflowStatus.APPROVED
        }

        val effectiveApprover = when {
            initialStatus != WorkflowStatus.APPROVED -> null
            hasValidOverride -> overrideApprover
            else -> actor
        }

        val txId = db.transactionDao().insertHeader(
            LedgerTransactionEntity(
                date = req.date,
                commandType = req.commandType,
                paymentMethod = req.paymentMethod,
                accountProvider = req.accountProvider,
                paymentChannel = req.paymentChannel,
                counterpartyRef = req.counterpartyRef,
                expenseCategory = req.expenseCategory,
                description = req.description,
                posType = req.posType,
                principalAmount = req.principalAmount,
                feeCharged = req.feeCharged,
                providerCharge = req.providerCharge,
                posResultStatus = if (req.commandType == "POS / Transfer") "Successful" else "",
                discountAmount = req.discountAmount,
                totalAmount = req.totalAmount,
                rawText = req.rawText,
                status = initialStatus.label,
                statusNote = if (initialStatus == WorkflowStatus.PENDING) decision.reason else "",
                idempotencyHash = hash,
                createdByStaffId = actor.id,
                createdByName = actor.name,
                approvedByStaffId = effectiveApprover?.id,
                approvedByName = effectiveApprover?.name.orEmpty()
            )
        )

        if (req.lines.isNotEmpty()) {
            db.transactionDao().insertLines(
                req.lines.map { line ->
                    LedgerLineEntity(
                        transactionId = txId,
                        sku = line.sku,
                        productName = line.productName,
                        quantity = line.quantity,
                        unitLabel = line.unitLabel,
                        baseQty = line.baseQty,
                        stockGroupSku = line.stockGroupSku,
                        unitPriceOrCost = line.unitPriceOrCost,
                        lineTotal = line.lineTotal,
                        unitCostSnapshot = line.unitCostSnapshot
                    )
                }
            )
        }

        logAudit(
            actor,
            "CREATE_TX",
            "Transaction",
            txId.toString(),
            buildString {
                append("Created ${req.commandType} #${txId} (${initialStatus.label}) ₦${MoneyFormat.format(req.totalAmount)}")
                if (hasValidOverride && decision.requiresSupervisorApproval) {
                    append(" [Instant PIN override by ${overrideApprover?.name}]")
                } else if (decision.requiresSupervisorApproval) {
                    append(" [${decision.reason}]")
                }
            }
        )

        SaveTxResult.Saved(txId, initialStatus)
    }
