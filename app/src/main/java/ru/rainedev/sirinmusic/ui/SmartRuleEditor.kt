package ru.rainedev.sirinmusic.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings

private val ruleFields = listOf("tag", "artist", "album", "liked", "plays", "last_played", "year", "bpm", "lufs", "duration")
private val numberOperators = listOf("eq", "neq", "gt", "gte", "lt", "lte")
private val ruleSorts = listOf("id", "year_desc", "bpm", "last_played", "plays", "plays_desc")

@Composable
internal fun SmartRuleEditor(ruleJson: String, onChange: (String) -> Unit, enabled: Boolean) {
    val rule = remember(ruleJson) { runCatching { Json.parseToJsonElement(ruleJson).jsonObject }.getOrNull() }
    var field by remember { mutableStateOf("liked") }
    var operator by remember { mutableStateOf("eq") }
    var value by remember { mutableStateOf("") }
    var group by remember { mutableStateOf("all") }
    var advanced by remember { mutableStateOf(false) }
    var limitInput by remember(rule?.get("limit")) { mutableStateOf((rule?.get("limit") as? JsonPrimitive)?.content ?: "500") }
    fun update(key: String, element: JsonElement) {
        val current = rule ?: return
        onChange(JsonObject(current.toMutableMap().apply { put(key, element) }).toString())
    }
    if (rule != null) {
        Text(strings(R.string.smart_playlist_conditions), style = MaterialTheme.typography.titleSmall)
        listOf("all", "any").forEach { groupName ->
            val clauses = rule[groupName] as? JsonArray ?: JsonArray(emptyList())
            clauses.forEachIndexed { index, clause ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${if (groupName == "all") strings(R.string.smart_playlist_all) else strings(R.string.smart_playlist_any)}: " +
                        (clause as? JsonObject)?.let { obj ->
                            "${fieldLabel((obj["field"] as? JsonPrimitive)?.content.orEmpty())} " +
                                "${operatorLabel((obj["op"] as? JsonPrimitive)?.content.orEmpty())} " +
                                "${if ((obj["field"] as? JsonPrimitive)?.content == "liked") strings(R.string.smart_yes) else obj["value"]}"
                        }.orEmpty(), modifier = Modifier.weight(1f))
                    TextButton(onClick = { update(groupName, JsonArray(clauses.filterIndexed { i, _ -> i != index })) },
                        enabled = enabled) { Text(strings(R.string.smart_playlist_remove)) }
                }
            }
        }
        RuleChoice(strings(R.string.smart_playlist_group), group, listOf("all", "any"), enabled) { group = it }
        RuleChoice(strings(R.string.smart_playlist_field), field, ruleFields, enabled, ::fieldLabel) {
            field = it
            operator = if (it == "last_played") "older_than_days" else "eq"
            value = ""
        }
        RuleChoice(strings(R.string.smart_playlist_operator), operator, when (field) {
            "liked", "tag", "artist", "album" -> listOf("eq", "neq")
            "last_played" -> listOf("older_than_days", "newer_than_days")
            else -> numberOperators
        }, enabled, ::operatorLabel) { operator = it }
        if (field != "liked") OutlinedTextField(value, { value = it }, enabled = enabled,
            label = { Text(strings(R.string.smart_playlist_value)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            val parsed: JsonElement = when (field) {
                "liked" -> JsonPrimitive(true)
                "plays", "year", "bpm", "lufs", "duration", "last_played" -> JsonPrimitive(value.toDouble())
                else -> JsonPrimitive(value.trim())
            }
            val clause = buildJsonObject {
                put("field", field); put("op", operator); put("value", parsed)
            }
            val clauses = rule[group] as? JsonArray ?: JsonArray(emptyList())
            update(group, JsonArray(clauses + clause))
            value = ""
        }, enabled = enabled && when (field) {
            "liked" -> true
            "tag", "artist", "album" -> value.isNotBlank()
            else -> value.toDoubleOrNull()?.isFinite() == true
        }) {
            Text(strings(R.string.smart_playlist_add_condition))
        }
        RuleChoice(strings(R.string.smart_playlist_sort), (rule["sort"] as? JsonPrimitive)?.content ?: "id", ruleSorts, enabled, ::sortLabel) {
            update("sort", JsonPrimitive(it))
        }
        OutlinedTextField(limitInput, { text ->
            limitInput = text
            text.toIntOrNull()?.takeIf { it in 1..2000 }?.let { update("limit", JsonPrimitive(it)) }
        }, enabled = enabled, label = { Text(strings(R.string.smart_playlist_limit)) }, singleLine = true)
    }
    TextButton(onClick = { advanced = !advanced }) { Text(strings(R.string.smart_playlist_advanced)) }
    if (advanced || rule == null) OutlinedTextField(ruleJson, onChange, enabled = enabled,
        label = { Text(strings(R.string.smart_playlist_rule)) }, minLines = 5, maxLines = 10,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
}

@Composable
private fun RuleChoice(label: String, selected: String, options: List<String>, enabled: Boolean,
    optionLabel: @Composable (String) -> String = { it }, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled) { Text("$label: ${optionLabel(selected)}") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option -> DropdownMenuItem(text = { Text(optionLabel(option)) }, onClick = { onSelect(option); expanded = false }) }
        }
    }
}

@Composable
private fun fieldLabel(code: String): String {
    val label = when (code) {
    "tag" -> R.string.smart_field_tag
    "artist" -> R.string.smart_field_artist
    "album" -> R.string.smart_field_album
    "liked" -> R.string.smart_field_liked
    "plays" -> R.string.smart_field_plays
    "last_played" -> R.string.smart_field_last_played
    "year" -> R.string.smart_field_year
    "bpm" -> R.string.smart_field_bpm
    "lufs" -> R.string.smart_field_lufs
    "duration" -> R.string.smart_field_duration
        else -> return code
    }
    return strings(label)
}

@Composable
private fun operatorLabel(code: String): String {
    val label = when (code) {
    "eq" -> R.string.smart_op_eq
    "neq" -> R.string.smart_op_neq
    "gt" -> R.string.smart_op_gt
    "gte" -> R.string.smart_op_gte
    "lt" -> R.string.smart_op_lt
    "lte" -> R.string.smart_op_lte
    "older_than_days" -> R.string.smart_op_older
    "newer_than_days" -> R.string.smart_op_newer
        else -> return code
    }
    return strings(label)
}

@Composable
private fun sortLabel(code: String): String {
    val label = when (code) {
    "id" -> R.string.smart_sort_default
    "year_desc" -> R.string.smart_sort_year
    "bpm" -> R.string.smart_sort_bpm
    "last_played" -> R.string.smart_sort_last_played
    "plays" -> R.string.smart_sort_plays
    "plays_desc" -> R.string.smart_sort_plays_desc
        else -> return code
    }
    return strings(label)
}
