package com.example.domain.search

import com.example.data.db.dao.DirectoryDao
import com.example.domain.importer.ExternalSqliteSourceRepository
import com.example.domain.importer.ExternalSqliteExplorerRepository
import com.example.data.db.dao.ExceptionDao
import com.example.data.db.dao.InternalDirectoryDao
import com.example.data.db.model.CallerLookupResult
import com.example.data.db.model.CallerExternalRecordTarget
import com.example.data.db.model.DirectoryEntryWithDetails
import com.example.data.db.model.NameFrequency
import com.example.data.db.model.InternalDirectorySearchHit
import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

data class SearchResultItem(
    val details: DirectoryEntryWithDetails,
    val score: Double,
    val matchLabel: String
)

data class GroupedPhoneResult(
    val normalizedPhone: String,
    val displayPhone: String,
    val countryCode: String,
    val primaryName: String,
    val namesByFrequency: List<NameFrequency>,
    val entries: List<DirectoryEntryWithDetails>,
    val bestScore: Double
)

data class ExternalPhoneSearchResult(
    val name: String,
    val phone: String,
    val occurrences: Long,
    val sourceName: String
)

data class ExternalNameSearchResult(
    val name: String,
    val phone: String,
    val sourceName: String
)

data class ExternalRelationalSearchResult(
    val sourceId: Long,
    val sourceName: String,
    val hit: ExternalSqliteExplorerRepository.SearchHit,
    val details: ExternalSqliteExplorerRepository.RecordDetails
)

data class SearchResponse(
    val query: String,
    val isPhoneQuery: Boolean,
    val individualResults: List<SearchResultItem>,
    val groupedByPhone: List<GroupedPhoneResult>,
    val elapsedMillis: Long,
    val externalPhoneResults: List<ExternalPhoneSearchResult> = emptyList(),
    val externalNameResults: List<ExternalNameSearchResult> = emptyList(),
    val internalDirectoryResults: List<InternalDirectorySearchHit> = emptyList(),
    val externalRelationalResults: List<ExternalRelationalSearchResult> = emptyList()
)

class SearchEngine(
    private val directoryDao: DirectoryDao,
    private val exceptionDao: ExceptionDao,
    private val externalSqliteSources: ExternalSqliteSourceRepository? = null,
    private val internalDirectoryDao: InternalDirectoryDao? = null
) {
    suspend fun search(
        query: String,
        defaultRegion: String = "YE",
        limit: Int = 250
    ): SearchResponse = coroutineScope {
        val startNs = System.nanoTime()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return@coroutineScope SearchResponse(
                query = query,
                isPhoneQuery = false,
                individualResults = emptyList(),
                groupedByPhone = emptyList(),
                elapsedMillis = 0L
            )
        }

        val isPhone = PhoneNormalizer.looksLikePhoneQuery(trimmed)

        // Start comprehensive external-source lookup before local searches so SQLite/SQLCipher
        // runs concurrently with Room/FTS. The repository only uses original leading indexes.
        val relationalDeferred = async(Dispatchers.IO) {
            try {
                val terms = if (isPhone) {
                    val normalized = PhoneNormalizer.normalize(trimmed, defaultRegion)
                    PhoneNormalizer.externalLookupKeys(trimmed, normalized)
                } else {
                    listOf(trimmed)
                }
                externalSqliteSources?.searchEnabledRelationalRecords(
                    queries = terms,
                    isPhoneQuery = isPhone,
                    exactOnly = false,
                    limit = limit.coerceIn(1, 12)
                ).orEmpty().map { match ->
                    ExternalRelationalSearchResult(
                        sourceId = match.sourceId,
                        sourceName = match.sourceName,
                        hit = match.indexed.hit,
                        details = match.indexed.details
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptyList()
            }
        }

        val scoredResults: List<SearchResultItem> = if (isPhone) {
            searchByPhoneQuery(trimmed, defaultRegion, limit)
        } else {
            searchByNameQuery(trimmed, limit)
        }

        // External SQLite sources are part of the normal search screen, not caller-ID only.
        // The repository queries only native indexes in the original source file; it never
        // creates a sidecar, scans an unindexed table, or materializes the database in Room.
        val externalPhoneResults = if (isPhone) {
            val matches = try {
                val normalized = PhoneNormalizer.normalize(trimmed, defaultRegion)
                externalSqliteSources?.searchEnabledPhone(
                    PhoneNormalizer.externalLookupKeys(trimmed, normalized),
                    limit = limit.coerceIn(1, 250)
                ).orEmpty()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptyList()
            }
            matches.map { match ->
                ExternalPhoneSearchResult(
                    name = match.name,
                    phone = match.phone,
                    occurrences = match.occurrences,
                    sourceName = match.sourceName
                )
            }
        } else {
            emptyList()
        }

        val externalNameResults = if (!isPhone) {
            val matches = try {
                externalSqliteSources?.searchEnabledName(trimmed, limit = limit.coerceIn(1, 250))
                    .orEmpty()
                    // Keep name order significant in external sources too; the SQL query
                    // supplies indexed prefix candidates, and this score rejects any
                    // token-reordered candidate before it is presented to the user.
                    .filter { ArabicNormalizer.computeNameMatchScore(trimmed, it.name) >= MIN_NAME_MATCH_SCORE }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptyList()
            }
            matches.map { match ->
                ExternalNameSearchResult(
                    name = match.name,
                    phone = match.phone,
                    sourceName = match.sourceName
                )
            }
        } else {
            emptyList()
        }

        val internalResults = try {
            val internalDao = internalDirectoryDao
            if (internalDao == null) {
                emptyList()
            } else if (isPhone) {
                val normalized = PhoneNormalizer.normalize(trimmed, defaultRegion)
                val rawDigits = PhoneNormalizer.extractDigitsQuery(trimmed)
                val nationalDigits = normalized.nationalDigits.ifBlank {
                    when {
                        rawDigits.startsWith("00967") -> rawDigits.removePrefix("00967")
                        rawDigits.startsWith("967") && rawDigits.length > 3 -> rawDigits.removePrefix("967")
                        rawDigits.startsWith("0") && rawDigits.length > 1 -> rawDigits.removePrefix("0")
                        else -> rawDigits
                    }
                }
                internalDao.searchPhonePrefix(
                    normalizedPhone = normalized.normalizedPhone,
                    nationalDigits = nationalDigits,
                    digitsUpperBound = digitPrefixUpperBound(nationalDigits),
                    limit = limit.coerceIn(1, 500)
                )
            } else {
                val normalizedName = ArabicNormalizer.normalizeAndCondense(trimmed).first
                val ftsQuery = ArabicNormalizer.buildFtsQuery(normalizedName)
                if (ftsQuery.isBlank()) {
                    emptyList()
                } else {
                    // FTS token queries are order-insensitive. Re-score candidates against
                    // the full normalized phrase before showing them, so "حسن محمد" is not
                    // presented as a direct match for the query "محمد حسن".
                    (internalDao.searchNameHitsFts(ftsQuery, limit.coerceIn(1, 500)) +
                        internalDao.searchNameOnlyHitsFts(ftsQuery, limit.coerceIn(1, 500)))
                        .mapNotNull { hit ->
                            val score = ArabicNormalizer.computeNameMatchScore(trimmed, hit.rawName)
                            if (score >= MIN_NAME_MATCH_SCORE) score to hit else null
                        }
                        .sortedWith(
                            compareByDescending<Pair<Double, InternalDirectorySearchHit>> { it.first }
                                .thenByDescending { it.second.occurrences }
                                .thenBy { it.second.rawName }
                        )
                        .take(limit.coerceIn(1, 500))
                        .map { it.second }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptyList()
        }

        val externalRelationalResults = relationalDeferred.await()
        val grouped = buildGroupedByPhone(scoredResults)
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        SearchResponse(
            query = query,
            isPhoneQuery = isPhone,
            individualResults = scoredResults,
            groupedByPhone = grouped,
            elapsedMillis = elapsedMs,
            externalPhoneResults = externalPhoneResults,
            externalNameResults = externalNameResults,
            internalDirectoryResults = internalResults,
            externalRelationalResults = externalRelationalResults
        )
    }

    // National digits are ASCII 0-9. A lexicographic upper bound gives SQLite
    // a sargable range predicate over the existing nationalDigits index.
    private fun digitPrefixUpperBound(prefix: String): String =
        if (prefix.isEmpty()) "" else prefix.dropLast(1) + prefix.last().inc()

    private suspend fun searchByPhoneQuery(
        query: String,
        defaultRegion: String,
        limit: Int
    ): List<SearchResultItem> {
        val digits = PhoneNormalizer.extractDigitsQuery(query)
        val normalized = PhoneNormalizer.normalize(query, defaultRegion)
        val e164 = normalized.normalizedPhone
        val searchDigits = if (normalized.isValid && normalized.nationalDigits.isNotEmpty()) {
            normalized.nationalDigits
        } else {
            digits.trimStart('0').ifEmpty { digits }
        }

        // Prefer indexed exact/prefix lookups. A leading-wildcard contains scan is
        // intentionally deferred so common caller-ID/search queries do not scan the table.
        val primaryFastMatches = directoryDao.searchByPhoneFast(
            digits = searchDigits,
            digitsUpperBound = digitPrefixUpperBound(searchDigits),
            e164Query = e164,
            limit = limit
        )
        val extraFastMatches = if (searchDigits != digits && digits.isNotEmpty()) {
            directoryDao.searchByPhoneFast(
                digits = digits,
                digitsUpperBound = digitPrefixUpperBound(digits),
                e164Query = e164,
                limit = limit
            )
        } else {
            emptyList()
        }
        val fastMatches = primaryFastMatches + extraFastMatches

        // Preserve the previous embedded-digit behavior as a fallback for short/partial queries.
        val containsMatches = if (!normalized.isValid && fastMatches.size < limit) {
            val primaryContains = directoryDao.searchByPhoneContains(
                digits = searchDigits,
                rawQuery = query,
                limit = limit
            )
            val extraContains = if (searchDigits != digits && digits.isNotEmpty()) {
                directoryDao.searchByPhoneContains(
                    digits = digits,
                    rawQuery = query,
                    limit = limit
                )
            } else {
                emptyList()
            }
            primaryContains + extraContains
        } else {
            emptyList()
        }

        val merged = (fastMatches + containsMatches).distinctBy { it.entry.id }
        return merged.map { item ->
            val e = item.entry
            val score = when {
                e164.isNotEmpty() && e.normalizedPhone == e164 -> 1.0
                e.nationalDigits == searchDigits || e.nationalDigits == digits -> 0.98
                e.nationalDigits.startsWith(searchDigits) -> 0.90
                e.nationalDigits.endsWith(searchDigits) -> 0.85
                else -> 0.72
            }
            val label = when {
                score >= 0.98 -> "تطابق تام للرقم"
                score >= 0.85 -> "تطابق جزئي للرقم"
                else -> "يحتوي على الأرقام"
            }
            SearchResultItem(item, score, label)
        }.sortedWith(compareByDescending<SearchResultItem> { it.score }.thenByDescending { it.details.entry.id })
    }

    private suspend fun searchByNameQuery(
        query: String,
        limit: Int
    ): List<SearchResultItem> {
        val (normQuery, condensedQuery) = ArabicNormalizer.normalizeAndCondense(query)
        if (normQuery.isEmpty()) return emptyList()

        val candidateMap = LinkedHashMap<Long, DirectoryEntryWithDetails>()

        // 1. Fast FTS4 indexed search.
        val ftsQuery = ArabicNormalizer.buildFtsQuery(normQuery)
        if (ftsQuery.isNotEmpty()) {
            try {
                directoryDao.searchByFts(ftsQuery, limit)
                    .forEach { candidateMap[it.entry.id] = it }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // FTS can be unavailable on a damaged/rebuilding index; continue with fallback search.
            }
        }

        fun scoreCandidates(): List<SearchResultItem> =
            candidateMap.values.mapNotNull { item ->
                val score = ArabicNormalizer.computeSimilarity(
                    queryNorm = normQuery,
                    queryCondensed = condensedQuery,
                    targetNorm = item.entry.normalizedName,
                    targetCondensed = item.entry.condensedName
                )
                if (score >= MIN_NAME_MATCH_SCORE) {
                    val label = when {
                        score >= 0.97 -> "تطابق تام"
                        score >= 0.85 -> "تطابق مباشر"
                        score >= 0.68 -> "تطابق جزئي"
                        else -> "تطابق تقريبي"
                    }
                    SearchResultItem(item, score, label)
                } else {
                    null
                }
            }.sortedWith(
                compareByDescending<SearchResultItem> { it.score }
                    .thenBy { it.details.entry.rawName }
            )

        var scoredCandidates = scoreCandidates()

        // 2. Infix fallback. Its leading-wildcard LIKE cannot use the name B-tree indexes.
        // Avoid scanning the full legacy table when FTS already filled the requested result page.
        if (scoredCandidates.size < limit) {
            directoryDao.searchByNormalizedLike(normQuery, condensedQuery, limit).forEach {
                candidateMap.putIfAbsent(it.entry.id, it)
            }
            scoredCandidates = scoreCandidates()
        }

        // 3. Fuzzy candidate retrieval only while the scored result set is still sparse.
        if (scoredCandidates.size < minOf(40, limit)) {
            val firstToken = normQuery.split(' ').firstOrNull().orEmpty()
            val prefix = firstToken.take(2).ifEmpty { normQuery.take(2) }
            val condensedPrefix = condensedQuery.take(2)
            val fuzzyToken = firstToken.take(3).ifEmpty { firstToken }
            directoryDao.fetchFuzzyCandidates(
                prefix = prefix,
                condensedPrefix = condensedPrefix,
                token = fuzzyToken,
                limit = 600
            ).forEach { candidateMap.putIfAbsent(it.entry.id, it) }
            scoredCandidates = scoreCandidates()
        }

        return scoredCandidates.take(limit)
    }

    private fun buildGroupedByPhone(items: List<SearchResultItem>): List<GroupedPhoneResult> {
        val withPhones = items.filter { it.details.entry.normalizedPhone.isNotEmpty() }
        if (withPhones.isEmpty()) return emptyList()

        return withPhones.groupBy { it.details.entry.normalizedPhone }
            .map { (normPhone, groupItems) ->
                val entries = groupItems.map { it.details }
                val byNormalizedName = entries
                    .filter { it.entry.rawName.isNotBlank() }
                    .groupBy { it.entry.normalizedName }
                    .map { (normName, nameEntries) ->
                        val representative = nameEntries.groupBy { it.entry.rawName }
                            .maxByOrNull { it.value.size }?.key ?: nameEntries.first().entry.rawName
                        NameFrequency(
                            rawName = representative,
                            normalizedName = normName,
                            occurrenceCount = nameEntries.size,
                            sourcesSummary = nameEntries.map { it.sourceFileName }.distinct().joinToString("، "),
                            categoryName = nameEntries.firstNotNullOfOrNull { it.categoryName }
                        )
                    }
                    .sortedWith(compareByDescending<NameFrequency> { it.occurrenceCount }.thenBy { it.rawName })

                val firstEntry = entries.first().entry
                GroupedPhoneResult(
                    normalizedPhone = normPhone,
                    displayPhone = PhoneNormalizer.cleanForDisplay(firstEntry.rawPhone).ifBlank { normPhone },
                    countryCode = firstEntry.countryCode,
                    primaryName = byNormalizedName.firstOrNull()?.rawName ?: "بدون اسم",
                    namesByFrequency = byNormalizedName,
                    entries = entries,
                    bestScore = groupItems.maxOf { it.score }
                )
            }
            .sortedByDescending { it.bestScore }
    }

    private companion object {
        const val MIN_NAME_MATCH_SCORE = 0.42
    }

    suspend fun lookupForCaller(
        rawNumber: String,
        defaultRegion: String = "YE",
        simLabel: String? = null,
        respectExceptions: Boolean = true
    ): CallerLookupResult = coroutineScope {
        val norm = PhoneNormalizer.normalize(rawNumber, defaultRegion)
        val normPhone = norm.normalizedPhone
        val natDigits = norm.nationalDigits

        val isExempted = respectExceptions && exceptionDao.isSuppressedNumber(normPhone, rawNumber)
        if (isExempted) {
            return@coroutineScope CallerLookupResult(
                queriedRawNumber = rawNumber,
                normalizedNumber = normPhone.ifBlank { rawNumber },
                isExempted = true,
                primaryName = null,
                namesByFrequency = emptyList(),
                totalMatchingEntries = 0,
                simLabel = simLabel
            )
        }

        val hasLookupKey = normPhone.isNotEmpty() || natDigits.isNotEmpty()
        val externalKeys = if (hasLookupKey) {
            PhoneNormalizer.externalLookupKeys(rawNumber, norm)
        } else {
            emptyList()
        }

        val localNamesDeferred = async(Dispatchers.IO) {
            if (hasLookupKey) directoryDao.lookupCallerNamesByPhone(normPhone, natDigits) else emptyList()
        }
        val legacyExternalDeferred = async(Dispatchers.IO) {
            if (!hasLookupKey) emptyList() else try {
                externalSqliteSources?.lookupEnabledExactPhone(externalKeys).orEmpty()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptyList()
            }
        }
        val comprehensiveDeferred = async(Dispatchers.IO) {
            if (!hasLookupKey) {
                ExternalSqliteSourceRepository.ComprehensiveSearchResult(emptyList(), emptyList())
            } else try {
                externalSqliteSources?.searchEnabledRelationalRecords(
                    queries = externalKeys,
                    isPhoneQuery = true,
                    exactOnly = true,
                    limit = 8
                ) ?: ExternalSqliteSourceRepository.ComprehensiveSearchResult(emptyList(), emptyList())
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ExternalSqliteSourceRepository.ComprehensiveSearchResult(
                    emptyList(),
                    listOf("تعذر فحص قواعد SQLite المرتبطة: ${error.message ?: error.javaClass.simpleName}")
                )
            }
        }
        val compactNamesDeferred = async(Dispatchers.IO) {
            if (hasLookupKey) internalDirectoryDao?.lookupCallerNames(normPhone, natDigits).orEmpty()
            else emptyList()
        }

        val localNames = localNamesDeferred.await()
        val externalMatches = legacyExternalDeferred.await()
        val comprehensiveSearch = comprehensiveDeferred.await()
        val comprehensiveMatches = comprehensiveSearch.matches
        val compactNames = compactNamesDeferred.await()

        val comprehensiveNames = comprehensiveMatches.flatMap { match ->
            (listOf(match.indexed.details.record) + match.indexed.details.related.flatMap { it.records })
                .flatMap { record ->
                    record.fields.filter { (column, value) ->
                        column in setOf("names", "name") && !value.isNullOrBlank()
                    }.map { (column, value) ->
                        val name = value.orEmpty().trim()
                        NameFrequency(
                            rawName = name,
                            normalizedName = ArabicNormalizer.normalizeAndCondense(name).first.ifBlank { name },
                            occurrenceCount = 1,
                            sourcesSummary = "${match.sourceName} • ${record.table}.$column",
                            categoryName = null
                        )
                    }
                }
        }
        val comprehensiveDetails = comprehensiveSearch.coverageWarnings + comprehensiveMatches.flatMap { match ->
            val records = (listOf(match.indexed.details.record) + match.indexed.details.related.flatMap { it.records })
                .map { record ->
                    val fields = record.fields.mapNotNull { (column, value) ->
                        value?.takeIf { it.isNotBlank() }?.let { "${record.table}.$column: $it" }
                    }
                    (listOf("${match.sourceName} • ${record.table} • ROWID ${record.rowId}") + fields)
                        .joinToString(" • ")
                }
            records
        }.distinct().take(240)

        val externalNames = externalMatches.map { match ->
            val rawName = match.name.ifBlank { "بدون اسم" }
            val normalizedName = ArabicNormalizer.normalizeAndCondense(rawName).first.ifBlank { "بدون اسم" }
            NameFrequency(
                rawName = rawName,
                normalizedName = normalizedName,
                occurrenceCount = match.occurrences.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                sourcesSummary = match.sourceName,
                categoryName = null
            )
        } + comprehensiveNames

        val names = (localNames + compactNames + externalNames)
            .groupBy { it.normalizedName to it.rawName.trim() }
            .map { (_, group) ->
                val representative = group.maxByOrNull { it.occurrenceCount } ?: group.first()
                NameFrequency(
                    rawName = representative.rawName,
                    normalizedName = representative.normalizedName,
                    occurrenceCount = group.sumOf { it.occurrenceCount.toLong() }
                        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    sourcesSummary = group.flatMap { it.sourcesSummary.split("، ") }
                        .filter { it.isNotBlank() }.distinct().joinToString("، "),
                    categoryName = group.firstNotNullOfOrNull { it.categoryName }
                )
            }
            .sortedWith(compareByDescending<NameFrequency> { it.occurrenceCount }.thenBy { it.rawName })

        val totalEntries = names.sumOf { it.occurrenceCount.toLong() }
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

        CallerLookupResult(
            queriedRawNumber = rawNumber,
            normalizedNumber = normPhone.ifBlank { rawNumber },
            isExempted = false,
            primaryName = names.firstOrNull()?.rawName,
            namesByFrequency = names,
            totalMatchingEntries = totalEntries,
            simLabel = simLabel,
            externalRelationshipDetails = comprehensiveDetails,
            externalRecordTargets = comprehensiveMatches.map { match ->
                CallerExternalRecordTarget(
                    sourceId = match.sourceId,
                    sourceName = match.sourceName,
                    table = match.indexed.details.record.table,
                    rowId = match.indexed.details.record.rowId
                )
            }.distinctBy { "${it.sourceId}|${it.table}|${it.rowId}" }
        )
    }

    suspend fun getAllNamesAndEntriesForPhone(
        normalizedPhone: String,
        nationalDigits: String
    ): Pair<List<NameFrequency>, List<DirectoryEntryWithDetails>> {
        val names = directoryDao.lookupCallerNamesByPhone(normalizedPhone, nationalDigits)
        val entries = directoryDao.getAllEntriesForPhone(normalizedPhone, nationalDigits)
        return names to entries
    }
}
