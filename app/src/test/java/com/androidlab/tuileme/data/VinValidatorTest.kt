package com.androidlab.tuileme.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VinValidatorTest {

    private val vin = "LC0TEST0000000001"

    @Test
    fun normalize_trimsAndUppercases() {
        assertEquals(vin, VinValidator.normalize("  lc0test0000000001  "))
        assertEquals(vin, VinValidator.normalize("LC0TEST0000000001"))
        assertEquals("", VinValidator.normalize("   "))
        assertEquals("", VinValidator.normalize(""))
        // ı / i 的 Locale.ROOT 大写行为不受系统 locale 影响。
        assertEquals("ABC", VinValidator.normalize("abc"))
    }

    @Test
    fun isValid_acceptsExactly17AlphanumericsAfterNormalization() {
        assertTrue(VinValidator.isValid(vin))
        assertTrue(VinValidator.isValid("lc0test0000000001"))
        assertTrue(VinValidator.isValid("  lc0test0000000001  "))
        assertTrue(VinValidator.isValid("00000000000000000"))
        assertTrue(VinValidator.isValid("LC0TEST0000000002"))

        assertFalse(VinValidator.isValid(""))
        assertFalse(VinValidator.isValid("   "))
        assertFalse(VinValidator.isValid("LC0TEST000000000")) // 16 位
        assertFalse(VinValidator.isValid("LC0TEST00000000012")) // 18 位
        assertFalse(VinValidator.isValid("LC0TEST000000000-")) // 非法字符
        assertFalse(VinValidator.isValid("LC0TEST00000000 01")) // 中间空格不合法
        assertFalse(VinValidator.isValid("LC0TEST000000000车"))
        assertFalse(VinValidator.isValid("LC0TE_ C0000000001"))
        assertFalse(VinValidator.isValid("LC0TEST0000000001\nLC0TEST0000000001"))
    }

    @Test
    fun mask_showsFirst5AndLast4WithEightBullets() {
        // 契约示例：LC0TE••••••••0001（前 5 后 4，中间 8 个圆点，共 17 字符）。
        assertEquals("LC0TE••••••••0001", VinValidator.mask(vin))
        assertEquals(17, VinValidator.mask(vin).length)
        assertTrue(VinValidator.mask(vin).startsWith("LC0TE"))
        assertTrue(VinValidator.mask(vin).endsWith("0001"))
        assertFalse(VinValidator.mask(vin).contains("TEST"))
        // 小写/带空格输入也会先规范化再脱敏。
        assertEquals("LC0TE••••••••0001", VinValidator.mask("  lc0test0000000001 "))
    }

    @Test
    fun mask_neverLeaksFullShortInput() {
        assertEquals("", VinValidator.mask(""))
        assertEquals("", VinValidator.mask("   "))
        for (shortVin in listOf("A", "AB", "ABC", "ABCD", "ABCDE", "ABCDEF", "ABCDEFGH")) {
            val masked = VinValidator.mask(shortVin)
            assertFalse("短串也不应原样返回: $shortVin", masked == shortVin)
            assertTrue(masked.contains("•"))
        }
        // 17 位任意 VIN 都应脱敏且保留前 5 后 4。
        val masked = VinValidator.mask("ABCDEFGHIJKLMNOPQ")
        assertEquals("ABCDE••••••••NOPQ", masked)
    }
}
