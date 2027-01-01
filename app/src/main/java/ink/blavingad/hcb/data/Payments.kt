package ink.blavingad.hcb.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class PayoutMethod(val type: String? = null, val summary: String? = null)

@Serializable
data class Payee(
    val id: String = "", val name: String = "", val email: String = "",
    val managed: Boolean = false, val entity_type: String? = null,
    val payout_method: PayoutMethod? = null, val archived_at: String? = null, val created_at: String? = null,
)

@Serializable
data class PaymentAttempt(
    val status: String? = null, val status_text: String? = null,
    val transaction_id: String? = null, val failed_at: String? = null, val created_at: String? = null,
)

@Serializable
data class Payment(
    val id: String = "", val status: String = "", val status_text: String? = null,
    val amount_cents: Long = 0, val currency: String = "USD", val purpose: String = "",
    val classification: String? = null, val cancelable: Boolean = false, val retryable: Boolean = false,
    val payout_method: PayoutMethod? = null, val latest_attempt: PaymentAttempt? = null,
    val payee: Payee? = null, val payee_id: String? = null,
    val organization_id: String? = null, val created_at: String? = null,
)

private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
private fun jsonBody(o: JsonObject) = o.toString().toRequestBody("application/json".toMediaType())

suspend fun Api.payees(org: String, after: String? = null, query: String? = null, email: String? = null): Paginated<Payee> {
    val q = buildList {
        add("organization_id=${enc(org)}")
        if (!query.isNullOrBlank()) add("q=${enc(query.trim())}")
        if (!email.isNullOrBlank()) add("email=${enc(email.trim())}")
        add("limit=50")
        if (after != null) add("after=${enc(after)}")
    }.joinToString("&")
    return get("payees?$q", Paginated.serializer(Payee.serializer()))
}

suspend fun Api.allPayees(org: String): List<Payee> {
    val out = mutableListOf<Payee>()
    var after: String? = null
    do {
        val page = payees(org, after)
        out += page.data
        after = page.data.lastOrNull()?.id
        if (!page.has_more || after == null) return out
    } while (true)
    return out
}

suspend fun Api.createPayee(org: String, name: String, email: String, managed: Boolean = false, entityType: String? = null): Payee {
    val body = buildJsonObject {
        put("organization_id", org)
        put("payee", buildJsonObject {
            put("name", name.trim()); put("email", email.trim())
            if (managed) { put("managed", true); put("entity_type", entityType ?: "person") }
        })
    }
    return json.decodeFromString(Payee.serializer(), raw("payees", "POST", jsonBody(body)))
}

suspend fun Api.payments(org: String, after: String? = null): Paginated<Payment> {
    val q = "payments?organization_id=${enc(org)}&expand=payee&limit=50" + (after?.let { "&after=${enc(it)}" } ?: "")
    return get(q, Paginated.serializer(Payment.serializer()))
}

/** A managed payout method, or null to keep the payee's saved details / let the recipient enter their own. */
data class NewPayoutMethod(val type: String, val fields: Map<String, String>)

/** POST /payments is multipart: a receipt or invoice is required, even for a managed payee. */
suspend fun Api.createPayment(
    org: String, payeeId: String, amountCents: Long, purpose: String, classification: String,
    files: List<Pair<ByteArray, String>>, payoutMethod: NewPayoutMethod? = null,
): Payment {
    require(files.isNotEmpty()) { "Attach a receipt or invoice" }
    val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("organization_id", org)
        .addFormDataPart("payment[payee_id]", payeeId)
        .addFormDataPart("payment[amount_cents]", amountCents.toString())
        .addFormDataPart("payment[purpose]", purpose.trim())
        .addFormDataPart("payment[classification]", classification)
        .apply {
            files.forEach { (bytes, name) ->
                val mime = when (name.substringAfterLast('.', "").lowercase()) {
                    "pdf" -> "application/pdf"
                    "png" -> "image/png"
                    "heic", "heif" -> "image/heic"
                    else -> "image/jpeg"
                }
                addFormDataPart("payment[file][]", name, bytes.toRequestBody(mime.toMediaType()))
            }
            if (payoutMethod != null) {
                addFormDataPart("payment[payout_method][type]", payoutMethod.type)
                payoutMethod.fields.filterValues { it.isNotBlank() }.forEach { (k, v) ->
                    addFormDataPart("payment[payout_method][$k]", v.trim())
                }
            }
        }.build()
    return json.decodeFromString(Payment.serializer(), raw("payments", "POST", body))
}

suspend fun Api.cancelPayment(id: String): Payment =
    json.decodeFromString(Payment.serializer(), raw("payments/$id/cancel", "POST").ifBlank { "{}" })

suspend fun Api.retryPayment(id: String): Payment =
    json.decodeFromString(Payment.serializer(), raw("payments/$id/retry", "POST").ifBlank { "{}" })
