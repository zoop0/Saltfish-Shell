package com.sukisu.nova.ui.onboarding

import android.content.Context

object OnboardingStore {
    private const val PREFS = "saltfish_onboarding"
    private const val KEY_COMPLETED = "completed"
    private const val KEY_AGREEMENT_ACCEPTED = "agreement_accepted"

    fun isCompleted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_COMPLETED, false)

    fun markCompleted(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_COMPLETED, true).apply()
    }

    fun isAgreementAccepted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AGREEMENT_ACCEPTED, false)

    fun markAgreementAccepted(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AGREEMENT_ACCEPTED, true).apply()
    }
}