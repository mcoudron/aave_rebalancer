# wBTC Treasury — Android App (Chaquopy)

This is an Android wrapper around the **unchanged** `aave_rebalancer.py` strategy.
It uses [Chaquopy](https://chaquo.com/chaquopy/) to run the exact same Python code
on-device, and a small Kotlin UI so you can **execute cycles manually**.

> The strategy logic (bootstrap, borrow → swap → supply, sell surplus → repay,
> BASE floor, average-cost tracking, dry-run, SQLite state) is **identical** to the
> command-line version. The Python file `app/src/main/python/aave_rebalancer.py`
> is a byte-for-byte copy of the repo-root script.

---

## How it works

```
┌─────────────────────┐      config JSON       ┌──────────────────────┐
│  MainActivity.kt    │ ─────────────────────► │  bridge.py           │
│  (UI, inputs,       │                        │  • sets os.environ   │
│   buttons, log)     │ ◄───────────────────── │  • reloads module    │
└─────────────────────┘   log / status JSON    │  • calls run_cycle   │
                                                │        ▼             │
                                                │  aave_rebalancer.py  │
                                                │  (UNCHANGED logic)   │
                                                └──────────────────────┘
```

`bridge.py` pushes the UI settings into `os.environ`, then imports/reloads
`aave_rebalancer.py` so its module-level config constants pick up the values —
exactly as running the CLI with a `.env` file would. stdout and the logger are
captured and returned so the app shows the same log output as the CLI.

### Buttons
| Button | Equivalent CLI command |
|--------|------------------------|
| **Run One Cycle** | `python aave_rebalancer.py --once` |
| **Reset BASE** | `python aave_rebalancer.py --reset-base --once` |
| **Refresh Status** | read-only snapshot (no transactions) |

The SQLite database (`treasury.db`) is stored in the app's private storage
(`filesDir`), so your BASE and average-cost state persist between runs.

---

## Building

1. Open the `android/` folder in **Android Studio** (Hedgehog or newer).
2. Let Gradle sync. The first build downloads the Python interpreter and the
   pip dependencies (`web3`, `eth-account`, `requests`, `python-dotenv`) — this
   can take a few minutes.
3. Build & run on a device or emulator.

> **ABI note:** native crypto wheels (`coincurve`/`cffi`, pulled in by
> `eth-account`) ship only for `arm64-v8a` and `x86_64`. The Gradle config
> already restricts to those ABIs — use a 64-bit device or a 64-bit emulator
> image.

### Command line
```bash
cd android
./gradlew assembleDebug
# APK -> app/build/outputs/apk/debug/app-debug.apk
```

---

## Usage

1. Launch the app.
2. Fill in **RPC URL** and **Private Key** (stored only in the app's private
   `SharedPreferences`, never leaves the device).
3. Adjust strategy parameters (Target LTV, Sell fraction, Slippage, minimums).
4. Keep **Dry-run ON** for the first runs — nothing is broadcast, you only see
   what *would* happen in the log.
5. Tap **Save Configuration → Refresh Status** to confirm it reads your Aave
   position.
6. When ready, turn **Dry-run OFF** and tap **Run One Cycle**.

---

## Security notes

- The private key is stored in app-private `SharedPreferences`. This is far less
  secure than a hardware wallet or a server-side signer. Use a dedicated wallet
  with limited funds.
- Android can kill background work, so this app is designed for **manual**
  execution — you tap to run a cycle. For an automated daily cadence, run the
  CLI/server version instead.
- Always test with `DRY_RUN` on before going live.

---

## Disclaimer

Educational software provided as-is. DeFi carries smart-contract, liquidation,
and market risk. Use at your own risk.
