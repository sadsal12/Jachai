package com.jachai.app.account;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ValidateTest {
    @Test
    public void bangladeshiMobiles() {
        assertTrue(Validate.phone("880", "01712345678"));
        assertTrue(Validate.phone("880", "01712-345 678"));
        assertTrue(Validate.phone("880", "+8801712345678"));
        assertTrue(Validate.phone("880", "1712345678"));
        assertTrue(Validate.phone("880", "০১৭১২৩৪৫৬৭৮"));  // Bangla keyboard
        assertFalse(Validate.phone("880", "01212345678")); // 012 isn't a mobile prefix
        assertFalse(Validate.phone("880", "0171234567"));  // one digit short
        assertFalse(Validate.phone("880", ""));
    }

    @Test
    public void otherCountries() {
        assertTrue(Validate.phone("44", "07911 123456"));
        assertTrue(Validate.phone("44", "+44 7911 123456"));
        assertTrue(Validate.phone("966", "0501234567"));
        assertFalse(Validate.phone("44", "123"));
    }

    @Test
    public void digitsConvertsBanglaNumerals() {
        assertEquals("01712345678", Validate.digits("০১৭১২-৩৪৫৬৭৮"));
        assertEquals("", Validate.digits(null));
    }

    @Test
    public void emails() {
        assertTrue(Validate.email("rahima@example.com"));
        assertTrue(Validate.email("  rahima.begum+news@mail.co.uk "));
        assertFalse(Validate.email("rahima@example"));
        assertFalse(Validate.email("rahima example.com"));
        assertFalse(Validate.email("@example.com"));
        assertFalse(Validate.email(null));
    }

    @Test
    public void names() {
        assertTrue(Validate.name("রহিমা"));
        assertFalse(Validate.name("   "));
        assertFalse(Validate.name(null));
    }

    @Test
    public void checkableText() {
        assertTrue(Validate.checkableText("Govt giving free laptops to all"));
        assertTrue(Validate.checkableText("সরকার সবাইকে ফ্রি ল্যাপটপ দিচ্ছে"));
        assertFalse(Validate.checkableText("   hi   "));
        assertFalse(Validate.checkableText("!!!!!!!!!!!!!!"));
        assertFalse(Validate.checkableText("😀😀😀😀😀😀😀😀"));
        assertFalse(Validate.checkableText(null));
    }
}
