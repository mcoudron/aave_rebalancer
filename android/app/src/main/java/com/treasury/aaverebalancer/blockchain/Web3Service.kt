package com.treasury.aaverebalancer.blockchain

import org.web3j.abi.FunctionEncoder
import org.web3j.abi.FunctionReturnDecoder
import org.web3j.abi.TypeReference
import org.web3j.abi.datatypes.*
import org.web3j.abi.datatypes.Function
import org.web3j.abi.datatypes.generated.Uint16
import org.web3j.abi.datatypes.generated.Uint256
import org.web3j.crypto.Credentials
import org.web3j.crypto.RawTransaction
import org.web3j.crypto.TransactionEncoder
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameterName
import org.web3j.protocol.core.methods.request.Transaction
import org.web3j.protocol.core.methods.response.TransactionReceipt
import org.web3j.protocol.http.HttpService
import org.web3j.utils.Numeric
import java.math.BigInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class Web3Service(
    val rpcUrl: String, 
    private val privateKey: String?,
    val signingMethod: String = "internal",
    val manualAddress: String? = null
) {

    private val web3j = Web3j.build(HttpService(rpcUrl))
    private val credentials = if (signingMethod == "internal" && privateKey != null) Credentials.create(privateKey) else null

    val walletAddress: String? get() = if (signingMethod == "internal") credentials?.address else manualAddress

    // ── Generic Call ─────────────────────────────────────────────────────────

    private suspend fun call(contract: String, function: Function): List<Type<*>> = withContext(Dispatchers.IO) {
        val encodedFunction = FunctionEncoder.encode(function)
        val from = walletAddress
        val response = web3j.ethCall(
            Transaction.createEthCallTransaction(from, contract, encodedFunction),
            DefaultBlockParameterName.LATEST
        ).send()
        
        if (response.hasError()) {
            val errorMsg = response.error.message
            when {
                errorMsg.contains("429") || errorMsg.contains("Rate limit") ->
                    throw RuntimeException("RPC Rate Limit Exceeded (429). Please try a different endpoint or wait.")
                errorMsg.contains("execution reverted") ->
                    throw RuntimeException("Execution Reverted: The contract call failed on-chain. Verify your address and network.")
                else -> throw RuntimeException("RPC Error: $errorMsg")
            }
        }
        
        val value = response.value
        if (value == null || value == "0x") {
            throw RuntimeException("Empty response from contract at $contract. Check RPC/Network.")
        }
        
        FunctionReturnDecoder.decode(value, function.outputParameters)
    }

    // ── ERC20 ────────────────────────────────────────────────────────────────

    suspend fun getTokenBalance(token: String, wallet: String): BigInteger {
        val function = Function(
            "balanceOf",
            listOf(Address(wallet)),
            listOf(object : TypeReference<Uint256>() {})
        )
        val result = call(token, function)
        if (result.isEmpty()) throw RuntimeException("Failed to decode response")
        return result[0].value as BigInteger
    }

    suspend fun getTokenDecimals(token: String): Int {
        val function = Function(
            "decimals",
            emptyList(),
            listOf(object : TypeReference<Uint256>() {})
        )
        val result = call(token, function)
        if (result.isEmpty()) throw RuntimeException("Failed to decode decimals response")
        return (result[0].value as BigInteger).toInt()
    }

    suspend fun getAllowance(token: String, owner: String, spender: String): BigInteger {
        val function = Function(
            "allowance",
            listOf(Address(owner), Address(spender)),
            listOf(object : TypeReference<Uint256>() {})
        )
        val result = call(token, function)
        if (result.isEmpty()) throw RuntimeException("Failed to decode response")
        return result[0].value as BigInteger
    }

    // ── Aave Oracle ──────────────────────────────────────────────────────────

    suspend fun getPriceOracleAddress(): String {
        val function = Function(
            "getPriceOracle",
            emptyList(),
            listOf(object : TypeReference<Address>() {})
        )
        val result = call(BlockchainConstants.AAVE_POOL_ADDRESSES_PROVIDER, function)
        if (result.isEmpty()) throw RuntimeException("Failed to decode PriceOracle address")
        return result[0].value as String
    }

    suspend fun getAssetPrice(asset: String, oracleAddress: String = BlockchainConstants.AAVE_ORACLE_ADDRESS): BigInteger {
        val function = Function(
            "getAssetPrice",
            listOf(Address(asset)),
            listOf(object : TypeReference<Uint256>() {})
        )
        val result = call(oracleAddress, function)
        if (result.isEmpty()) throw RuntimeException("Failed to decode response")
        return result[0].value as BigInteger
    }

    // ── Aave Pool ────────────────────────────────────────────────────────────

    data class AaveAccountData(
        val totalCollateralBase: BigInteger,
        val totalDebtBase: BigInteger,
        val availableBorrowsBase: BigInteger,
        val currentLiquidationThreshold: BigInteger,
        val ltv: BigInteger,
        val healthFactor: BigInteger
    )

    suspend fun getUserAccountData(user: String): AaveAccountData {
        val function = Function(
            "getUserAccountData",
            listOf(Address(user)),
            listOf(
                object : TypeReference<Uint256>() {},
                object : TypeReference<Uint256>() {},
                object : TypeReference<Uint256>() {},
                object : TypeReference<Uint256>() {},
                object : TypeReference<Uint256>() {},
                object : TypeReference<Uint256>() {}
            )
        )
        val result = call(BlockchainConstants.AAVE_POOL_ADDRESS, function)
        if (result.size < 6) throw RuntimeException("Failed to decode Aave account data (got ${result.size} params)")
        return AaveAccountData(
            result[0].value as BigInteger,
            result[1].value as BigInteger,
            result[2].value as BigInteger,
            result[3].value as BigInteger,
            result[4].value as BigInteger,
            result[5].value as BigInteger
        )
    }

    // ── Transactions ─────────────────────────────────────────────────────────

    suspend fun executeTransaction(to: String, function: Function): String = withContext(Dispatchers.IO) {
        val encodedFunction = FunctionEncoder.encode(function)

        if (signingMethod == "external") {
            val uri = "ethereum:$to@137?data=$encodedFunction"
            throw SignatureRequestException(uri, "Execute ${function.name} on $to")
        }

        val creds = credentials ?: throw IllegalStateException("No private key provided and signing method is internal")
        val nonce = web3j.ethGetTransactionCount(creds.address, DefaultBlockParameterName.LATEST).send().transactionCount
        val gasPrice = web3j.ethGasPrice().send().gasPrice

        val rawTransaction = RawTransaction.createTransaction(
            nonce,
            gasPrice,
            BigInteger.valueOf(500000), // Gas limit
            to,
            encodedFunction
        )

        val signedMessage = TransactionEncoder.signMessage(rawTransaction, creds)
        val hexValue = Numeric.toHexString(signedMessage)

        val ethSendTransaction = web3j.ethSendRawTransaction(hexValue).send()
        if (ethSendTransaction.hasError()) {
            throw RuntimeException("Tx Error: ${ethSendTransaction.error.message}")
        }
        ethSendTransaction.transactionHash
    }

    suspend fun executeRawTransaction(to: String, data: String, value: BigInteger = BigInteger.ZERO): String = withContext(Dispatchers.IO) {
        if (signingMethod == "external") {
            val valStr = if (value > BigInteger.ZERO) "&value=${value.toString()}" else ""
            val uri = "ethereum:$to@137?data=$data$valStr"
            throw SignatureRequestException(uri, "Execute raw transaction on $to")
        }

        val creds = credentials ?: throw IllegalStateException("No private key provided and signing method is internal")
        val nonce = web3j.ethGetTransactionCount(creds.address, DefaultBlockParameterName.LATEST).send().transactionCount
        val gasPrice = web3j.ethGasPrice().send().gasPrice

        val rawTransaction = RawTransaction.createTransaction(
            nonce,
            gasPrice,
            BigInteger.valueOf(1000000), // Higher limit for swaps
            to,
            value,
            data
        )

        val signedMessage = TransactionEncoder.signMessage(rawTransaction, creds)
        val hexValue = Numeric.toHexString(signedMessage)

        val ethSendTransaction = web3j.ethSendRawTransaction(hexValue).send()
        if (ethSendTransaction.hasError()) {
            throw RuntimeException("Raw Tx Error: ${ethSendTransaction.error.message}")
        }
        ethSendTransaction.transactionHash
    }

    suspend fun approve(token: String, spender: String, amount: BigInteger): String {
        val function = Function(
            "approve",
            listOf(Address(spender), Uint256(amount)),
            emptyList()
        )
        return executeTransaction(token, function)
    }

    suspend fun aaveSupply(asset: String, amount: BigInteger): String {
        val function = Function(
            "supply",
            listOf(Address(asset), Uint256(amount), Address(walletAddress), Uint16(0)),
            emptyList()
        )
        return executeTransaction(BlockchainConstants.AAVE_POOL_ADDRESS, function)
    }

    suspend fun aaveBorrow(asset: String, amount: BigInteger): String {
        val function = Function(
            "borrow",
            listOf(Address(asset), Uint256(amount), Uint256(2), Uint16(0), Address(walletAddress)),
            emptyList()
        )
        return executeTransaction(BlockchainConstants.AAVE_POOL_ADDRESS, function)
    }

    suspend fun aaveRepay(asset: String, amount: BigInteger): String {
        val function = Function(
            "repay",
            listOf(Address(asset), Uint256(amount), Uint256(2), Address(walletAddress)),
            emptyList()
        )
        return executeTransaction(BlockchainConstants.AAVE_POOL_ADDRESS, function)
    }
}
