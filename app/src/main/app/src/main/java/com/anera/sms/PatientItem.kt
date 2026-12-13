package com.anera.sms

data class PatientItem(
    val id: Int,
    val name: String,
    val phone: String,
    val appointmentDate: String,
    var status: String = "بانتظار الإرسال"
)
