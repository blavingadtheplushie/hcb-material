package ink.blavingad.hcb.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ink.blavingad.hcb.container
import ink.blavingad.hcb.data.NewPayoutMethod
import ink.blavingad.hcb.data.allPayees
import ink.blavingad.hcb.data.createPayee
import ink.blavingad.hcb.data.createPayment
import ink.blavingad.hcb.data.parseCents
import ink.blavingad.hcb.data.payees
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Attachment(val uri: String, val name: String)

private val payoutTypes = listOf(
    "ach_transfer" to "US bank (ACH)",
    "check" to "Mail a check",
    "international_wire" to "International wire",
)

private fun payoutFields(type: String): List<Field> = when (type) {
    "ach_transfer" -> listOf(
        Field("routing_number", "Routing number", type = KeyboardType.Number),
        Field("account_number", "Account number", type = KeyboardType.Number),
    )
    "check" -> listOf(
        Field("address_line1", "Address"), Field("address_line2", "Apt, suite", optional = true),
        Field("address_city", "City"), Field("address_state", "State"),
        Field("address_postal_code", "ZIP", type = KeyboardType.Number),
    )
    else -> listOf(
        Field("recipient_name", "Recipient legal name"), Field("recipient_country", "Country code (FR, DE…)"),
        Field("account_number", "IBAN / account number"), Field("bic_code", "BIC / SWIFT"),
        Field("address_line1", "Address"), Field("address_line2", "Address line 2", optional = true),
        Field("address_city", "City"), Field("address_state", "Region", optional = true),
        Field("address_postal_code", "Postal code"),
    )
}

/** New v4 Payments flow: choose/create a payee, attach the required receipt, then pay. */
@Composable
fun PaymentSheet(orgId: String, orgName: String, canManage: Boolean, onDismiss: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val c = ctx.container
    val snack = LocalSnack.current
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val payees = rememberLoadable("payees", orgId) {
        if (!canManage) emptyList() else runCatching { c.api.allPayees(orgId) }.getOrDefault(emptyList())
    }
    var selected by rememberSaveable { mutableStateOf<String?>(null) } // payee id, or "new"
    var query by rememberSaveable { mutableStateOf("") }
    var managed by rememberSaveable { mutableStateOf(false) }
    var payoutType by rememberSaveable { mutableStateOf("ach_transfer") }
    val values = remember { androidx.compose.runtime.mutableStateMapOf<String, String>() }
    var files by remember { mutableStateOf<List<Attachment>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        files = (files + uris.map { uri ->
            val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: "receipt"
            Attachment(uri.toString(), name)
        }).distinctBy { it.uri }.take(5)
    }
    val isNew = selected == "new"
    var duplicates by remember { mutableStateOf<List<ink.blavingad.hcb.data.Payee>>(emptyList()) }
    LaunchedEffect(isNew) { if (!isNew) duplicates = emptyList() }
    var duplicateOverrideEmail by rememberSaveable { mutableStateOf<String?>(null) }
    val email = values["email"].orEmpty().trim()
    val duplicate = duplicates.firstOrNull { it.email.equals(email, true) }?.takeUnless { duplicateOverrideEmail.equals(email, true) }
    val list = payees.data.orEmpty().filter {
        query.isBlank() || it.name.contains(query, true) || it.email.contains(query, true)
    }
    val payee = payees.data.orEmpty().firstOrNull { it.id == selected }
    val needsPayout = isNew && managed || payee?.managed == true && payee.payout_method == null
    val amount = parseCents(values["amount"] ?: "")
    val valid = canManage && amount != null && amount <= 50_000 && !values["purpose"].isNullOrBlank() && files.isNotEmpty() &&
        (if (isNew) !values["name"].isNullOrBlank() && email.isNotBlank() else selected != null) &&
        (!needsPayout || payoutFields(payoutType).all { it.optional || !values[it.key].isNullOrBlank() })

    suspend fun checkDuplicate() {
        if (!isNew || email.isBlank() || duplicateOverrideEmail.equals(email, true)) {
            duplicates = emptyList()
            return
        }
        duplicates = c.api.payees(orgId, email = email).data.filter { it.email.equals(email, true) }
    }

    suspend fun submit() {
        checkDuplicate()
        if (isNew && duplicate != null) {
            error("This email already belongs to a payee. Choose the existing payee or use a different email.")
            return
        }
        val id = if (isNew) c.api.createPayee(orgId, values["name"]!!, email, managed,
            if (managed) values["entity_type"]?.ifBlank { null } ?: "person" else null).id
        else selected!!
        val method = if (needsPayout) NewPayoutMethod(payoutType, payoutFields(payoutType).associate { it.key to (values[it.key] ?: "") }) else null
        val uploads = withContext(Dispatchers.IO) {
            files.map { a ->
                val bytes = ctx.contentResolver.openInputStream(Uri.parse(a.uri))?.use { it.readBytes() }
                    ?: error("Couldn't read ${a.name}")
                bytes to a.name
            }
        }
        c.api.createPayment(orgId, id, amount!!, values["purpose"]!!,
            values["classification"]?.ifBlank { null } ?: "general_services", uploads, method)
    }

    ModalBottomSheet(onDismissRequest = { if (!busy) onDismiss() }, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("New payment", style = MaterialTheme.typography.headlineSmallEmphasized)
            Text("for $orgName · the recipient and HCB are emailed automatically", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!canManage) Text("Only managers can create payments. You can still follow them in Money moves.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)

            Text("Recipient", style = MaterialTheme.typography.titleSmallEmphasized)
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search payees") })
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                list.take(12).forEach { p ->
                    FilterChip(selected == p.id, {
                        selected = p.id; error = null
                    }, {
                        Text(p.name + if (p.managed) " · managed" else "")
                    })
                }
                FilterChip(isNew, { selected = "new"; error = null }, { Text("+ New payee") })
            }
            if (payees.error != null) Text("Couldn't load payees: ${payees.error}", color = MaterialTheme.colorScheme.error)
            if (payee != null) Text(payee.email + listOfNotNull(payee.payout_method?.summary, if (payee.managed) "managed" else "recipient enters their own details").joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (isNew) {
                OutlinedTextField(values["name"] ?: "", { values["name"] = it }, Modifier.fillMaxWidth(), label = { Text("Recipient name") })
                OutlinedTextField(values["email"] ?: "", { values["email"] = it; duplicates = emptyList(); duplicateOverrideEmail = null }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Recipient email") }, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Email))
                if (duplicates.isNotEmpty()) {
                    Text("A payee already uses this email. Reuse it to avoid making the recipient onboard again:",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    duplicates.forEach { p ->
                        OutlinedButton(onClick = {
                            selected = p.id; duplicates = emptyList(); duplicateOverrideEmail = null; error = null
                        }, modifier = Modifier.fillMaxWidth()) { Text("Use ${p.name} · ${p.email}") }
                    }
                    TextButton(onClick = { duplicates = emptyList(); duplicateOverrideEmail = email; error = null }) {
                        Text("Create a separate payee anyway")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!managed, { managed = false }, { Text("They enter their details") })
                    FilterChip(managed, { managed = true }, { Text("I manage the details") })
                }
                if (managed) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("person" to "Person", "business" to "Business", "corporation" to "Corporation").forEach { (v, l) ->
                        FilterChip(values["entity_type"] == v || values["entity_type"] == null && v == "person", {
                            values["entity_type"] = v
                        }, { Text(l) })
                    }
                }
            }

            if (needsPayout) {
                HorizontalDivider()
                Text("Payout method · saved for future payments", style = MaterialTheme.typography.titleSmallEmphasized)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    payoutTypes.forEach { (v, l) -> FilterChip(payoutType == v, { payoutType = v }, { Text(l) }) }
                }
                payoutFields(payoutType).forEach { f ->
                    OutlinedTextField(values[f.key] ?: "", { values[f.key] = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(if (f.optional) "${f.label} (optional)" else f.label) },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = f.type))
                }
            }

            HorizontalDivider()
            OutlinedTextField(values["amount"] ?: "", { values["amount"] = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Amount (USD, max $500 via API)") },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = values["amount"]?.isNotBlank() == true && (amount == null || amount > 50_000))
            OutlinedTextField(values["purpose"] ?: "", { values["purpose"] = it }, Modifier.fillMaxWidth(), label = { Text("What it's for") })
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("general_services" to "General services", "goods" to "Goods", "attorney_or_medical_services" to "Attorney / medical").forEach { (v, l) ->
                    FilterChip((values["classification"] ?: "general_services") == v, { values["classification"] = v }, { Text(l) })
                }
            }
            OutlinedButton(onClick = { pick.launch(arrayOf("image/*", "application/pdf")) }, enabled = !busy) {
                Icon(Icons.Outlined.AttachFile, null); Text("  Attach receipt / invoice (${files.size})")
            }
            files.forEach { f -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Outlined.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                Text(f.name, style = MaterialTheme.typography.bodySmall)
            } }
            Text("Required by the payments api. Use the website for payments over $500.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Button(enabled = valid && canManage && !busy, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes(), onClick = {
                busy = true; error = null
                scope.launch {
                    try { submit(); onDone(); snack("Payment created"); sheet.hide(); onDismiss() }
                    catch (e: Exception) { error = e.message ?: "Payment failed" }
                    finally { busy = false }
                }
            }) {
                if (busy) LoadingIndicator(Modifier.padding(end = 8.dp), color = MaterialTheme.colorScheme.onPrimary)
                Text("Create payment")
            }
        }
    }
}
