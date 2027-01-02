package com.example.domain.importer

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Decodes the two structured payloads stored by logsdb without changing the source database.
 *
 * The reference APK treats phone_accounts as a JSON array of objects and prefixes "{" to
 * phone_more_data_row before parsing it as a JSON object. Malformed values are retained as
 * raw text so forensic data is never silently discarded.
 */
object ExternalSqliteStructuredFieldParser {
    data class ParsedObject(
        val title: String,
        val fields: List<Pair<String, String>>,
        val rawFallback: String? = null
    )

    private val labels = mapOf(
        "phone_model" to "موديل الهاتف",
        "phone_brand" to "ماركة الهاتف",
        "bluetooth_name" to "اسم البلوتوث",
        "meid1" to "معرّف MEID",
        "networkoperatorname" to "اسم شبكة الاتصالات",
        "subscriberid" to "معرّف المشترك",
        "phonename" to "اسم الهاتف",
        "simoperatorname" to "اسم مشغّل الشريحة",
        "line1number" to "رقم الخط",
        "simserialnumber" to "الرقم التسلسلي للشريحة",
        "iso" to "ISO",
        "simiso" to "SIM ISO",
        "simcountryiso" to "رمز بلد الشريحة",
        "sim_type" to "نوع الشريحة",
        "account" to "الحساب",
        "username" to "اسم المستخدم",
        "user" to "المستخدم",
        "type" to "النوع",
        "provider" to "الخدمة",
        "email" to "البريد الإلكتروني"
    )

    fun labelForKey(key: String): String =
        labels[key.lowercase()] ?: key.replace('_', ' ')

    fun parsePhoneAccounts(raw: String?): List<ParsedObject> {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return emptyList()
        val array = try {
            JSONArray(value)
        } catch (_: JSONException) {
            return listOf(ParsedObject("قيمة الحسابات كما وردت", emptyList(), value))
        }
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.opt(index)
                when (item) {
                    is JSONObject -> add(
                        ParsedObject(
                            title = "الحساب ${index + 1}",
                            fields = readObject(item)
                        )
                    )
                    JSONObject.NULL, null -> Unit
                    else -> add(
                        ParsedObject(
                            title = "العنصر ${index + 1}",
                            fields = listOf("القيمة" to displayValue(item))
                        )
                    )
                }
            }
        }
    }

    fun parsePhoneMoreData(raw: String?): ParsedObject? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val candidate = if (value.startsWith("{")) value else "{$value}"
        return try {
            ParsedObject(
                title = "بيانات الجهاز والشريحة",
                fields = readObject(JSONObject(candidate))
            )
        } catch (_: JSONException) {
            ParsedObject(
                title = "بيانات الجهاز والشريحة كما وردت",
                fields = emptyList(),
                rawFallback = value
            )
        }
    }

    private fun readObject(json: JSONObject): List<Pair<String, String>> {
        val fields = mutableListOf<Pair<String, String>>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            fields += key to displayValue(json.opt(key))
        }
        return fields
    }

    private fun displayValue(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "—"
        is JSONObject, is JSONArray -> value.toString()
        else -> value.toString()
    }
}
