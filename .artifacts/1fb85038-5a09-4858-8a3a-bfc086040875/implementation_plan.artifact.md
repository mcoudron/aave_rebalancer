# Native Android Migration Plan

This plan outlines the steps to migrate the wBTC Treasury Rebalancer from a hybrid Python/Chaquopy implementation to a fully native Android application written in Kotlin.

## User Review Required

> [!IMPORTANT]
> This is a major refactoring that involves replacing all Python code with Kotlin.
> - **Web3**: We will use `web3j` for blockchain interactions.
> - **Storage**: We will use `Room` for database and `EncryptedSharedPreferences` for the private key.
> - **Networking**: We will use `Retrofit` for Paraswap API calls.
> - **Dependency Change**: Chaquopy will be removed entirely, significantly reducing APK size and build complexity.

## Proposed Changes

### 1. Build Configuration
Update `build.gradle` to add required native libraries.

#### [MODIFY] [app/build.gradle](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/build.gradle)
* Remove `com.chaquo.python` plugin and `python` block.
* Add dependencies:
    * `org.web3j:core:4.8.8-android` (Web3)
    * `androidx.room:room-runtime`, `androidx.room:room-ktx` (Database)
    * `com.squareup.retrofit2:retrofit`, `com.squareup.retrofit2:converter-gson` (Networking)
    * `androidx.security:security-crypto` (Secure Storage)

---

### 2. Data Layer (Persistence)
Implement Room database to replace the current SQLite script.

#### [NEW] [TreasuryDatabase.kt](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/data/db/TreasuryDatabase.kt)
* Define `Trade` and `Snapshot` entities.
* Define `State` entity for BASE and average cost tracking.
* Create DAOs for CRUD operations.

---

### 3. Blockchain Layer (Web3)
Implement contract wrappers and transaction handling.

#### [NEW] [AaveService.kt](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/blockchain/AaveService.kt)
* Implement `getUserAccountData` call using `web3j`.
* Implement `supply`, `borrow`, `repay` transaction builders.
* Oracle price fetching (`getAssetPrice`).

#### [NEW] [TokenService.kt](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/blockchain/TokenService.kt)
* ERC20 balance and approval checks.

---

### 4. Networking Layer (Swaps)
Implement Paraswap API client.

#### [NEW] [ParaswapClient.kt](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/data/api/ParaswapClient.kt)
* Define Retrofit interface for `/prices` and `/transactions`.
* Data classes for Swap routes and transaction params.

---

### 5. Domain Layer (Strategy)
Port the rebalancing logic from `aave_rebalancer.py`.

#### [NEW] [RebalancerStrategy.kt](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/domain/RebalancerStrategy.kt)
* `runCycle()`: Implementation of the borrow/swap/supply and sell/swap/repay loops.
* `updateAvgCost()`: Logic for calculating weighted average cost.
* `bootstrap()`: Initial state setup.

---

### 6. UI & Integration
Connect the UI to the new native services.

#### [MODIFY] [MainActivity.kt](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/MainActivity.kt)
* Remove `Python.start()` and bridge calls.
* Use `EncryptedSharedPreferences` for sensitive data.
* Inject `RebalancerStrategy` and call its native Kotlin methods.

---

### 7. Cleanup
Remove all Python-related artifacts.

#### [DELETE] [aave_rebalancer.py](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/aave_rebalancer.py)
#### [DELETE] [bridge.py](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/python/bridge.py)
#### [DELETE] [requirements.txt](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/requirements.txt)

## Verification Plan

### Automated Tests
* Unit tests for `RebalancerStrategy` logic (mocking blockchain and API calls).
* Room migration tests if necessary (though we can start fresh).

### Manual Verification
* Run the app, enter RPC and (test) Private Key.
* Use **Refresh Status** to verify `web3j` can read Aave positions.
* Perform a **Dry Run** and verify logs match the logic in the original Python script.
