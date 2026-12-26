package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.keyName

/** Longest name a key or a wallet takes, so a pasted paragraph cannot stretch the rows. */
internal const val KEY_NAME_MAX = 40

/** The name the user gave the phone key [fingerprint] (8 lowercase hex). */
data class PhoneKeyName(val fingerprint: String, val name: String)

/** A key or a wallet the user can name. The ids are the book's, and a phone key is named by its place. */
sealed interface NameTarget {
    sealed interface Key : NameTarget

    sealed interface Wallet : NameTarget

    data class PhoneKey(val place: Place) : Key

    data class SavedKey(val id: String) : Key

    data class SingleSig(val id: String) : Wallet

    data class Hardware(val id: String) : Wallet

    data class Vault(val id: String) : Wallet
}

/** How [Names.rename] ended. Only [Saved] shows the new name. */
enum class NameSave {
    Saved,
    Blank,

    /** Another key has the name, or for a wallet another wallet of any kind. */
    Taken,

    /** The book cannot be judged or written now, or no longer holds the key or wallet. */
    NotSaved,
}

/**
 * The one owner of the names a user gives. Names live in [book] only: nothing here reaches a key's record, a descriptor, an id or a
 * guard key. [wallets] says which phone keys there are.
 */
class Names internal constructor(private val book: SavedVaults, private val wallets: Wallets) {
    /** The name on screen now, or null when [target] is gone. */
    fun of(target: NameTarget): String? = book.current.run {
        when (target) {
            is NameTarget.PhoneKey -> phoneKey(target.place)?.keyName
            is NameTarget.SavedKey -> keys.find { it.id == target.id }?.label
            is NameTarget.SingleSig -> singleSigs.find { it.id == target.id }?.name
            is NameTarget.Hardware -> hardware.find { it.id == target.id }?.name
            is NameTarget.Vault -> vaults.find { it.id == target.id }?.name
        }
    }

    /** Gives [target] the name [typed]. The unchanged name is always [NameSave.Saved], also one longer than [KEY_NAME_MAX] that came from a file. */
    fun rename(target: NameTarget, typed: String): NameSave {
        val now = of(target) ?: return NameSave.NotSaved
        val name = nameFrom(typed, target, now) ?: return NameSave.Blank
        if (name == now) return NameSave.Saved
        val owner = (target as? NameTarget.PhoneKey)?.let { phoneKey(it.place) }?.run { vaultsOwner() ?: fingerprint }.orEmpty()
        var outcome = NameSave.NotSaved
        // Decided inside the edit, on the newest book, so two renames never both take one name.
        val saved = book.editSaved { b ->
            if (name in takenBut(target, b)) {
                outcome = NameSave.Taken
                return@editSaved b
            }
            outcome = NameSave.Saved
            b.withoutStaleKeyNames().withName(target, name, owner)
        }
        return if (saved || outcome == NameSave.Taken) outcome else NameSave.NotSaved
    }

    /** What [rename] would answer now, with nothing saved. [NameSave.Saved] means the name is free, not that the book can be written. */
    fun check(target: NameTarget, typed: String): NameSave {
        val now = of(target) ?: return NameSave.NotSaved
        val name = nameFrom(typed, target, now) ?: return NameSave.Blank
        return if (name != now && name in takenBut(target, book.current)) NameSave.Taken else NameSave.Saved
    }

    /** The name [target] gets from [typed], which is [now] when that was typed. Null when nothing in it can be seen. */
    private fun nameFrom(typed: String, target: NameTarget, now: String): String? {
        val clean = cleanName(typed)
        val mock = target is NameTarget.SavedKey && book.current.keys.any { it.id == target.id && it.isMock }
        return when {
            clean.isEmpty() -> null
            clean == now -> now
            mock -> mockLabel(clean, KEY_NAME_MAX)
            else -> cutName(clean).trimEnd()
        }
    }

    /**
     * For a phone key that was just made or imported. When another key has its automatic name already, it gets and keeps the first free
     * one of "มือถือ <place + 10>", "มือถือ <place + 20>" and on, numbers no place has. Also drops a name an earlier key left at [place],
     * which may be of the same words. [isNew] is false once the user may have named the key, and a name it shows then stays.
     */
    fun settlePhoneKey(place: Place, isNew: Boolean = true) {
        val session = phoneKey(place) ?: return
        if (!isNew && session.keyName != place.keyName) return
        val target = NameTarget.PhoneKey(place)
        val taken = keyNamesBut(target, book.current)
        if (place.keyName !in taken && place !in book.current.phoneKeyNames) return
        val names = sequenceOf(place.keyName) + generateSequence(place.number + Place.COUNT) { it + Place.COUNT }.map { "มือถือ $it" }
        book.editSaved { it.withName(target, names.first { name -> name !in taken }, session.vaultsOwner() ?: session.fingerprint) }
    }

    /** Without the names of places that hold no key, left by a drop that failed. [keyNamesBut] does not count them, so a key may take one. */
    private fun VaultBook.withoutStaleKeyNames(): VaultBook {
        val held = wallets.listed.map { it.place } + wallets.unopened.keys
        return copy(phoneKeyNames = phoneKeyNames.filterKeys { it in held })
    }

    private fun phoneKey(place: Place): OnboardingSession? = wallets.listed.find { it.place == place }?.session

    private fun takenBut(target: NameTarget, book: VaultBook): List<String> =
        if (target is NameTarget.Key) keyNamesBut(target, book) else book.walletNamesBut(target)

    /** The name of every key, which a key not saved yet may not take. */
    val keyNames: List<String> get() = keyNamesBut(null, book.current)

    /** The name of every key but [target]: the phone's keys, its places that did not open, and [book]'s saved keys. */
    private fun keyNamesBut(target: NameTarget?, book: VaultBook): List<String> =
        wallets.listed.filter { NameTarget.PhoneKey(it.place) != target }.map { it.session.keyName } +
            wallets.unopened.keys.map(wallets::unopenedName) +
            book.keys.filter { NameTarget.SavedKey(it.id) != target }.map { it.label }
}

/** Pure. This book with [target] named [name]. A phone key's entry also takes its [fingerprint], and its automatic name needs no entry. */
internal fun VaultBook.withName(target: NameTarget, name: String, fingerprint: String = ""): VaultBook = when (target) {
    is NameTarget.PhoneKey -> copy(
        phoneKeyNames = if (name == target.place.keyName) phoneKeyNames - target.place else phoneKeyNames + (target.place to PhoneKeyName(fingerprint.lowercase(), name)),
    )
    is NameTarget.SavedKey -> copy(keys = keys.map { if (it.id == target.id) it.copy(label = name) else it })
    is NameTarget.SingleSig -> copy(singleSigs = singleSigs.map { if (it.id == target.id) it.copy(name = name) else it })
    is NameTarget.Hardware -> copy(hardware = hardware.map { if (it.id == target.id) it.copy(name = name) else it })
    is NameTarget.Vault -> copy(vaults = vaults.map { if (it.id == target.id) it.copy(name = name) else it })
}

/** The name of every wallet of this book, of any kind. */
internal val VaultBook.walletNames: List<String> get() = walletNamesBut(null)

private fun VaultBook.walletNamesBut(target: NameTarget?): List<String> =
    singleSigs.filter { NameTarget.SingleSig(it.id) != target }.map { it.name } +
        hardware.filter { NameTarget.Hardware(it.id) != target }.map { it.name } +
        vaults.filter { NameTarget.Vault(it.id) != target }.map { it.name }

/** "Wallet <number>" for a new several-key wallet, or the next number after it that no wallet has in its name. */
internal fun VaultBook.vaultName(number: Int): String = freeNumbered("Wallet", number.toLong(), walletNames)

/**
 * Pure. The name a wallet read from [fileName] takes as this book's wallet [number]: the file's own name cut to [KEY_NAME_MAX], or when
 * another wallet has that, the first free "<name> <n>" that fits in [KEY_NAME_MAX], n from 2, or from one past the number the name ends
 * in, so a second "Wallet 1" is "Wallet 2". [vaultName] when the file gives no name.
 */
internal fun VaultBook.importedName(fileName: String, number: Int): String {
    val own = cleanName(cutName(walletNameFromFile(fileName)))
    if (own.isEmpty()) return vaultName(number)
    if (own !in walletNames) return own
    val last = own.substringAfterLast(' ', "").takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull()
        ?: return freeNumbered(own, 2, walletNames, KEY_NAME_MAX)
    return freeNumbered(own.substringBeforeLast(' ').trimEnd(), last + 1L, walletNames, KEY_NAME_MAX)
}

/** The number [name] carries after "[base] ", or null. */
internal fun numberAfter(base: String, name: String): Int? = if (name.startsWith("$base ")) name.removePrefix("$base ").toIntOrNull() else null

/**
 * "[base] <number>", or the next number after it that is not in [taken], [base] cut ([cutName]) so each is at most [max] units. Long,
 * because a user can type the highest Int into a name.
 */
internal fun freeNumbered(base: String, number: Long, taken: Collection<String>, max: Int = Int.MAX_VALUE): String =
    generateSequence(number) { it + 1 }.map { "${cutName(base, max - " $it".length).trimEnd()} $it" }.first { it !in taken }

/** [text] on one line, with no space or invisible character at its ends. "" when nothing in it can be seen. */
internal fun cleanName(text: String): String =
    text.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim { it.isBlankOrFormat() }
        .let { clean -> if (clean.all { it.isBlankOrFormat() || it in INVISIBLE }) "" else clean }

private fun Char.isBlankOrFormat(): Boolean = isWhitespace() || category == CharCategory.FORMAT

/** Marks, letters and a symbol that draw nothing: joiners, variation selectors, Hangul fillers and the blank Braille pattern. */
private const val INVISIBLE =
    "\u034F\u115F\u1160\u17B4\u17B5\u180B\u180C\u180D\u180F\u2800\u3164\uFFA0" +
        "\uFE00\uFE01\uFE02\uFE03\uFE04\uFE05\uFE06\uFE07\uFE08\uFE09\uFE0A\uFE0B\uFE0C\uFE0D\uFE0E\uFE0F"

/**
 * At most [max] UTF-16 units of [text], without the last letter when its vowel, tone mark or second surrogate would be cut off. Looks back
 * four units, the most a Thai letter carries, so a held vowel key cannot empty the text.
 */
internal fun cutName(text: String, max: Int = KEY_NAME_MAX): String {
    if (text.length <= max) return text
    val whole = (max downTo maxOf(1, max - 4)).firstOrNull { !text[it].belongsToTheOneBefore() && text[it - 1] !in LEADING_VOWELS }
    return text.take(whole ?: if (text[max].isLowSurrogate()) max - 1 else max)
}

/** Thai vowels written before the letter they belong to. */
private val LEADING_VOWELS = '\u0E40'..'\u0E44'

/** A second surrogate, a mark of any script, or a Thai vowel written after its letter. */
private fun Char.belongsToTheOneBefore(): Boolean =
    isLowSurrogate() || isMark() || this in '\u0E30'..'\u0E3A' || this == '\u0E45'

internal fun Char.isMark(): Boolean =
    category == CharCategory.NON_SPACING_MARK || category == CharCategory.COMBINING_SPACING_MARK || category == CharCategory.ENCLOSING_MARK

private const val MOCK_ENDING = " · จำลอง"

/** [name] with the ending that says the key is a mock, [max] units with it. Null when [name] is only the ending. */
internal fun mockLabel(name: String, max: Int = Int.MAX_VALUE): String? =
    cutName(cleanName(name.removeSuffix(MOCK_ENDING.trim())), max - MOCK_ENDING.length).trimEnd().ifEmpty { null }?.plus(MOCK_ENDING)

/** The line a name field shows for [result], null once it is saved. [health] is the book's. */
internal fun nameSaveLine(target: NameTarget, result: NameSave, health: VaultsHealth): String? = when (result) {
    NameSave.Saved -> null
    NameSave.Blank -> "ใส่ชื่อก่อนบันทึก"
    NameSave.Taken -> if (target is NameTarget.Key) KEY_NAME_TAKEN_LINE else "มี Wallet อื่นใช้ชื่อนี้แล้ว"
    NameSave.NotSaved -> when (health) {
        VaultsHealth.Damaged, VaultsHealth.Newer -> vaultsNoticeText(health)
        VaultsHealth.KeyGone -> START_LIST_FIRST_LINE
        VaultsHealth.Ok, VaultsHealth.SaveFailed -> "บันทึกชื่อไม่สำเร็จ ชื่อเดิมยังอยู่ ลองอีกครั้ง"
    }
}

internal const val KEY_NAME_TAKEN_LINE = "มีกุญแจอื่นใช้ชื่อนี้แล้ว"
