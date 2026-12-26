package com.mebit.app.data

import com.mebit.app.BiometricResult
import com.mebit.app.Biometrics
import com.mebit.app.feature.send.removeReason

enum class DeleteAuthOutcome { Passed, Cancelled, Failed }

internal const val DELETE_AUTH_FAILED_LINE = "ยืนยันตัวตนไม่สำเร็จ · ยังไม่ได้ลบ"

internal suspend fun confirmOwnerForDelete(biometrics: Biometrics, targetName: String): DeleteAuthOutcome = confirmOwnerFor(biometrics, removeReason(targetName))

internal suspend fun confirmOwnerFor(biometrics: Biometrics, reason: String): DeleteAuthOutcome {
    if (!biometrics.available()) return DeleteAuthOutcome.Failed
    return when (biometrics.authenticate(reason, allowPasscode = true)) {
        BiometricResult.Success -> DeleteAuthOutcome.Passed
        BiometricResult.Cancelled -> DeleteAuthOutcome.Cancelled
        BiometricResult.Failed, BiometricResult.LockedOut, is BiometricResult.Unavailable -> DeleteAuthOutcome.Failed
    }
}
