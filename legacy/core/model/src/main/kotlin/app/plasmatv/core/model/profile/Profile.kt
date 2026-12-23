package app.plasmatv.core.model.profile

import java.util.UUID

@JvmInline
value class ProfileId(val value: String) {
    init {
        require(UUID.fromString(value).toString() == value)
    }

    companion object {
        fun new() = ProfileId(UUID.randomUUID().toString())
    }
}

enum class ProfileColor(val argb: Long) {
    lavender(0xffc7b6f7), mint(0xff8fe3c0), sky(0xff8cc8f5), peach(0xfff7b98c),
    rose(0xfff5a3b9), lemon(0xffebd67a), aqua(0xff7fd8d8), silver(0xffc9c7d6),
}

data class Profile(
    val id: ProfileId,
    val name: String,
    val color: ProfileColor,
    val hasPin: Boolean,
    val createdAt: Long,
    val schemaVersion: Int = 1,
) {
    init {
        require(name == name.trim() && name.codePointCount(0, name.length) in 1..20)
    }

    val initial: String get() = name.codePoints().filter(Character::isLetter).findFirst()
        .orElse(name.codePointAt(0)).let { String(Character.toChars(it)).uppercase() }
}
