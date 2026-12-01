package com.retailshop.voice.data

object SessionManager {
    @Volatile
    var currentStaff: StaffProfileEntity? = null
}
