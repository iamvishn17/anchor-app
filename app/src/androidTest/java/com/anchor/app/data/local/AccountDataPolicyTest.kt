package com.anchor.app.data.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@RunWith(AndroidJUnit4::class)
class AccountDataPolicyTest {
    @Test
    fun sameAccountReauthenticationPreservesUnsentLocalData() {
        assertFalse(shouldClearAccountData("account-a", "account-a", false, true))
    }

    @Test
    fun switchingAccountsClearsPreviousAccountLocalData() {
        assertTrue(shouldClearAccountData("account-a", "account-b", true, true))
    }

    @Test
    fun unownedLocalDataIsNotAssignedToTheFirstSignedInAccount() {
        assertTrue(shouldClearAccountData(null, "account-a", false, true))
    }

    @Test
    fun firstSignInWithoutLocalDataDoesNotRequireCleanup() {
        assertFalse(shouldClearAccountData(null, "account-a", false, false))
    }
}
