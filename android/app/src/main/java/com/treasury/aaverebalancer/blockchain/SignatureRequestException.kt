package com.treasury.aaverebalancer.blockchain

class SignatureRequestException(
    val uri: String,
    val description: String
) : Exception("Signature required: $description")
