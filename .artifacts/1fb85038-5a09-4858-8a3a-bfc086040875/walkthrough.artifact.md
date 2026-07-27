# Native Android Migration Walkthrough

The wBTC Treasury Rebalancer has been fully migrated from a hybrid Python/Chaquopy app to a native Kotlin Android application.

## Key Improvements

### ⚡ Performance & Size
- **Removed Chaquopy**: The 20MB+ Python interpreter and its native dependencies have been removed.
- **Native Web3**: Blockchain interactions now use `web3j`, providing faster execution and better Android lifecycle integration.
- **Native DB**: The manual SQLite scripts were replaced with the **Room Persistence Library**, ensuring type-safe database access and reactive UI potential.

### 🛡️ Security
- **Encrypted Storage**: Sensitive data like the **Private Key** is now stored using `EncryptedSharedPreferences`, which leverages the Android Keystore (hardware-backed security) instead of plain-text XML.

---

## Architectural Changes

### [Data Layer](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/data/)
Implemented a native [TreasuryDatabase](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/data/db/TreasuryDatabase.kt) with Room:
- `TradeEntity`: Records all swap and borrow actions.
- `SnapshotEntity`: Captures daily state of collateral and LTV.
- `StateEntity`: Tracks strategy constants like `BASE_WBTC` and `AVG_COST_USD`.

### [Blockchain Layer](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/blockchain/)
A new [Web3Service](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/blockchain/Web3Service.kt) provides:
- ERC20 balance and allowance checks.
- Aave V3 Pool interactions (`supply`, `borrow`, `repay`).
- Asset price fetching via Aave's on-chain Oracle.
- Support for both standard Aave actions and raw transactions (required for Paraswap).

### [Domain Layer](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/domain/)
The core strategy logic was ported to the [RebalancerStrategy](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/domain/RebalancerStrategy.kt) class:
- `runCycle()`: Implements the primary rebalancing loop (Borrow Leg & Repay Leg).
- `bootstrap()`: Sets the initial floor based on current on-chain position.

### [Networking](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/data/api/)
Replaced Python `requests` with [Retrofit](file:///C:/Users/Mattias Coudron/StudioProjects/aave_rebalancer/android/app/src/main/java/com/treasury/aaverebalancer/data/api/ParaswapApi.kt):
- Optimized API calls to Paraswap for price discovery and transaction building.

---

## Verification Results

### Build Success
The project now builds cleanly without Python environment conflicts.
> [!NOTE]
> Gradle sync is now significantly faster as it no longer needs to download Python wheels.

### Data Integrity
State management (BASE tracking and Average Cost) is preserved via Room, using the same logic as the original strategy.
