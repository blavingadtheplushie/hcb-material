package ink.blavingad.hcb.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ink.blavingad.hcb.container
import ink.blavingad.hcb.data.Paginated
import ink.blavingad.hcb.data.Payment
import ink.blavingad.hcb.data.canManagePayments
import ink.blavingad.hcb.data.canReadPayments
import ink.blavingad.hcb.data.cancelPayment
import ink.blavingad.hcb.data.payments
import ink.blavingad.hcb.data.retryPayment
import ink.blavingad.hcb.ui.EmptyState
import ink.blavingad.hcb.ui.ErrorState
import ink.blavingad.hcb.ui.ListBottom
import ink.blavingad.hcb.ui.LocalNav
import ink.blavingad.hcb.ui.LocalSnack
import ink.blavingad.hcb.ui.RefreshBox
import ink.blavingad.hcb.ui.SectionHeader
import ink.blavingad.hcb.ui.SegmentedItem
import ink.blavingad.hcb.ui.money
import ink.blavingad.hcb.ui.openUrl
import ink.blavingad.hcb.ui.prettyDateTime
import ink.blavingad.hcb.ui.rememberLoadable
import ink.blavingad.hcb.ui.rememberPaged
import ink.blavingad.hcb.ui.skeletonRows
import kotlinx.coroutines.launch

@Composable
fun PaymentsScreen(orgId: String) {
    val ctx = LocalContext.current
    val c = ctx.container
    val nav = LocalNav.current
    val snack = LocalSnack.current
    val scope = rememberCoroutineScope()
    val org = rememberLoadable("payments-org", orgId) { c.api.organization(orgId) }
    val me = rememberLoadable("user") { c.api.user() }
    val o = org.data
    val canManage = o?.canManagePayments(me.data) == true
    val canRead = o?.canReadPayments(me.data) == true
    val frozen = o?.financially_frozen == true
    val payments = rememberPaged<Payment>("payments", orgId, canRead, idOf = { it.id }) { after ->
        if (canRead) c.api.payments(orgId, after) else Paginated()
    }
    var creating by rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    InfiniteLoader(list, payments)
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmCancel by rememberSaveable { mutableStateOf(false) }
    val payment = payments.items.orEmpty().firstOrNull { it.id == selected }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    fun replace(updated: Payment) {
        val old = payment
        payments.items = payments.items?.map { if (it.id == updated.id) updated.copy(payee = updated.payee ?: it.payee) else it }
        if (old != null && updated.payee == null) selected = updated.id
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            LargeFlexibleTopAppBar(title = { Text("Payments") }, subtitle = { Text(o?.name ?: "Payees and payouts") },
                navigationIcon = { IconButton({ nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (o != null) IconButton({ ctx.openUrl("https://hcb.hackclub.com/${o.slug}/payments") }) { Icon(Icons.Outlined.OpenInNew, "Open on HCB") } },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface, scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer))
        },
    ) { pad ->
        if (org.error != null && o == null) ErrorState(org.error!!, { scope.launch { org.load() } }, Modifier.padding(pad))
        else if (!canRead && o != null && me.data != null) ErrorState("You don't have access to this organization's payments.", {}, Modifier.padding(pad))
        else RefreshBox(payments.loading && payments.items != null, { scope.launch { payments.refresh() } }, Modifier.fillMaxSize().padding(pad)) {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = ListBottom) {
                val items = payments.items
                if (items == null) {
                    if (payments.error != null) item { Text(payments.error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(32.dp)) }
                    else skeletonRows(6, key = "skpay")
                } else if (items.isEmpty()) {
                    item {
                        EmptyState(Icons.Outlined.Payments, "No payments yet", "Payments created here or on the web show up here.")
                        if (canManage && !frozen) Button(onClick = { creating = true }, modifier = Modifier.padding(horizontal = 32.dp), shapes = ButtonDefaults.shapes()) {
                            Icon(Icons.Outlined.Payments, null); Text("  New payment")
                        }
                    }
                } else {
                    item {
                    SectionHeader("${payments.total} payments")
                    if (canManage && !frozen) Button(onClick = { creating = true }, modifier = Modifier.padding(horizontal = 32.dp, vertical = 8.dp), shapes = ButtonDefaults.shapes()) {
                        Icon(Icons.Outlined.Payments, null); Text("  New payment")
                    }
                }
                    itemsIndexed(items, key = { _, p -> p.id }) { i, p ->
                        SegmentedItem(i, items.size, onClick = { selected = p.id }) {
                            ListItem(colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                leadingContent = { Icon(Icons.Outlined.Payments, null) },
                                headlineContent = { Text(p.payee?.name ?: p.payee_id ?: "Payment") },
                                supportingContent = { Text(listOfNotNull(p.status_text ?: p.status.replace('_', ' '), p.purpose,
                                    p.payout_method?.summary, p.latest_attempt?.status_text?.let { "transfer: $it" }).joinToString(" · ")) },
                                trailingContent = { Text(money(p.amount_cents), style = MaterialTheme.typography.titleMediumEmphasized) })
                        }
                    }
                }
            }
        }
    }

    if (creating && o != null) ink.blavingad.hcb.ui.PaymentSheet(orgId, o.name, canManage && !frozen,
        { creating = false }, {
            creating = false
            scope.launch { payments.refresh() }
        })

    if (payment != null) {
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { selected = null }, sheetState = sheet) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(money(payment.amount_cents) + " · " + (payment.payee?.name ?: "Payment"), style = MaterialTheme.typography.headlineSmallEmphasized)
                Text(payment.status_text ?: payment.status.replace('_', ' '), color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleMedium)
                Text(payment.purpose, style = MaterialTheme.typography.bodyLarge)
                payment.payee?.let { Text(it.email + if (it.managed) " · managed payee" else "", style = MaterialTheme.typography.bodyMedium) }
                payment.payout_method?.let { Text(listOfNotNull(it.type?.replace('_', ' '), it.summary).joinToString(" · "), style = MaterialTheme.typography.bodyMedium) }
                payment.latest_attempt?.let { a ->
                    Text("Latest transfer: " + listOfNotNull(a.status_text ?: a.status, a.failed_at?.let { "failed " + prettyDateTime(it) },
                        a.transaction_id?.let { "transaction $it" }).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                    if (a.transaction_id != null) TextButton({ nav.navigate("tx/$orgId/${a.transaction_id}") }) { Text("Open transaction") }
                }
                Text("Created " + prettyDateTime(payment.created_at), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (payment.cancelable && canManage) Button(onClick = { confirmCancel = true }, shapes = ButtonDefaults.shapes()) {
                        Icon(Icons.Outlined.Cancel, null); Text("  Cancel")
                    }
                    if (payment.retryable && canManage && !frozen) Button(onClick = {
                        scope.launch {
                            runCatching { c.api.retryPayment(payment.id) }
                                .onSuccess { replace(it); snack("Payment retried") }
                                .onFailure { snack(it.message ?: "Couldn't retry") }
                        }
                    }, shapes = ButtonDefaults.shapes()) { Icon(Icons.Outlined.Refresh, null); Text("  Retry") }
                    TextButton({ ctx.openUrl("https://hcb.hackclub.com/payments/${payment.id}") }) { Text("Open on web") }
                }
            }
        }
    }
    if (confirmCancel && payment != null) AlertDialog(
        onDismissRequest = { confirmCancel = false },
        icon = { Icon(Icons.Outlined.Cancel, null) },
        title = { Text("Cancel this payment?") },
        text = { Text("${money(payment.amount_cents)} to ${payment.payee?.name ?: "this payee"}. Its transfer will be canceled too.") },
        confirmButton = { TextButton({
            confirmCancel = false
            scope.launch {
                runCatching { c.api.cancelPayment(payment.id) }
                    .onSuccess { replace(it); snack("Payment canceled") }
                    .onFailure { snack(it.message ?: "Couldn't cancel") }
            }
        }) { Text("Cancel payment") } },
        dismissButton = { TextButton({ confirmCancel = false }) { Text("Keep it") } },
    )
}
