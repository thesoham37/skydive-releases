package com.soham.skydive.security

import java.util.Locale

enum class LicenseClassification {
    APACHE_2_0,
    MIT,
    BSD,
    LLAMA_COMMUNITY,
    GEMMA_TERMS,
    CUSTOM_REVIEW_REQUIRED,
    UNKNOWN,
}

data class LicenseAssessment(
    val rawIdentifier: String?,
    val classification: LicenseClassification,
    val requiresExplicitAcceptance: Boolean,
    val summary: String,
)

object LicensePolicy {
    fun classify(rawLicense: String?): LicenseAssessment {
        val cleaned = rawLicense?.trim().orEmpty()
        if (cleaned.isEmpty()) {
            return LicenseAssessment(
                rawIdentifier = rawLicense,
                classification = LicenseClassification.UNKNOWN,
                requiresExplicitAcceptance = true,
                summary = "License metadata missing; explicit user acknowledgement required before install.",
            )
        }

        val normalized = cleaned.lowercase(Locale.ROOT)
        return when {
            normalized == "apache-2.0" || normalized == "apache 2.0" || normalized == "apache-2" ->
                LicenseAssessment(
                    rawIdentifier = cleaned,
                    classification = LicenseClassification.APACHE_2_0,
                    requiresExplicitAcceptance = false,
                    summary = "Apache License 2.0 (permissive; preserve license notices).",
                )

            normalized == "mit" || normalized == "mit-0" ->
                LicenseAssessment(
                    rawIdentifier = cleaned,
                    classification = LicenseClassification.MIT,
                    requiresExplicitAcceptance = false,
                    summary = "MIT License (permissive; preserve copyright notice).",
                )

            normalized.startsWith("bsd-") || normalized == "bsd" || normalized == "0bsd" ->
                LicenseAssessment(
                    rawIdentifier = cleaned,
                    classification = LicenseClassification.BSD,
                    requiresExplicitAcceptance = false,
                    summary = "BSD License (permissive; preserve license notices).",
                )

            normalized.contains("llama") ->
                LicenseAssessment(
                    rawIdentifier = cleaned,
                    classification = LicenseClassification.LLAMA_COMMUNITY,
                    requiresExplicitAcceptance = true,
                    summary = "Meta Llama Community License terms apply; explicit user acceptance required.",
                )

            normalized.contains("gemma") ->
                LicenseAssessment(
                    rawIdentifier = cleaned,
                    classification = LicenseClassification.GEMMA_TERMS,
                    requiresExplicitAcceptance = true,
                    summary = "Google Gemma Terms of Use apply; explicit user acceptance required.",
                )

            normalized == "other" || normalized.contains("custom") || normalized.contains("cc-by-nc") ||
                normalized.contains("noncommercial") || normalized.contains("rail") ->
                LicenseAssessment(
                    rawIdentifier = cleaned,
                    classification = LicenseClassification.CUSTOM_REVIEW_REQUIRED,
                    requiresExplicitAcceptance = true,
                    summary = "Custom or restrictive license terms require manual review and explicit acceptance.",
                )

            normalized == "unknown" || normalized == "none" ->
                LicenseAssessment(
                    rawIdentifier = cleaned,
                    classification = LicenseClassification.UNKNOWN,
                    requiresExplicitAcceptance = true,
                    summary = "Unknown license; do not assume unrestricted rights without explicit review.",
                )

            else ->
                LicenseAssessment(
                    rawIdentifier = cleaned,
                    classification = LicenseClassification.CUSTOM_REVIEW_REQUIRED,
                    requiresExplicitAcceptance = true,
                    summary = "Unrecognized license identifier '$cleaned'; explicit review and acceptance required.",
                )
        }
    }
}
