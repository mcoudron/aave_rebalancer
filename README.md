# Aave V3 wBTC Treasury Manager – Polygon

A Python script that automates a **self-growing wBTC treasury** on Aave V3 (Polygon).

---

## Strategy Overview

```
┌──────────────────────────────────────────────────────┐
│ Daily cycle                                          │
│                                                      │
│  LTV < TARGET? ──YES──► Borrow USDC                 │
│                          Swap USDC → wBTC (Paraswap) │
│                          Supply wBTC to Aave          │
│                          Update avg cost             │
│                                                      │
│  price > avg_cost? ─YES─► Sell small % of surplus   │
│                            wBTC → USDC               │
│                            Repay Aave debt           │
│                            Raise BASE floor          │
└──────────────────────────────────────────────────────┘
```

### Key rules

| Rule | Detail |
|------|--------|
| **Never go below BASE** | BASE = wBTC collateral at first run (or after `--reset-base`). The position only grows. |
| **Borrow limit** | Borrow just enough USDC to reach `TARGET_LTV` (default 10 %). If LTV drifts above 10 % due to a price drop, **no action is taken**. |
| **Sell only surplus** | Only the wBTC above BASE is ever sold; and only a configurable fraction (`SELL_FRACTION`) of that surplus per cycle. |
| **Rising BASE** | After each repay cycle the BASE is updated to the new (higher) collateral level, locking in gains. |

---

## Requirements

- Python 3.11+
- A Polygon-compatible EOA wallet with MATIC for gas and wBTC already supplied to Aave V3
- Internet access (Paraswap API, Polygon RPC)

---

## Installation

```bash
git clone https://github.com/mcoudron/aave_rebalancer.git
cd aave_rebalancer

python -m venv .venv
source .venv/bin/activate        # Windows: .venv\Scripts\activate

pip install -r requirements.txt

cp .env.example .env
# Edit .env – fill in PRIVATE_KEY and adjust parameters
```

---

## Configuration

All settings live in `.env` (see `.env.example` for full documentation).

| Variable | Default | Description |
|----------|---------|-------------|
| `PRIVATE_KEY` | – | Your EOA private key |
| `RPC_URL` | `https://polygon-rpc.com` | Polygon JSON-RPC endpoint |
| `DRY_RUN` | `true` | Log actions without sending transactions |
| `TARGET_LTV` | `0.10` | Borrow target (10 %) |
| `SELL_FRACTION` | `0.10` | Fraction of surplus wBTC to sell per cycle |
| `SLIPPAGE_PCT` | `1.0` | Paraswap slippage tolerance (%) |
| `MIN_BORROW_USDC` | `10.0` | Minimum USDC to borrow per cycle |
| `MIN_SELL_WBTC` | `0.00001` | Minimum wBTC to sell per cycle |
| `DB_PATH` | `treasury.db` | SQLite database path |
| `CHECK_INTERVAL_S` | `86400` | Loop interval in seconds (default 24 h) |

---

## Usage

### Test first (dry-run, one cycle)
```bash
python aave_rebalancer.py --once
```

### Continuous loop (live)
```bash
# Set DRY_RUN=false in .env when ready
python aave_rebalancer.py
```

### One-shot execution (e.g. cron)
```bash
# crontab -e
# 0 8 * * * cd /path/to/aave_rebalancer && .venv/bin/python aave_rebalancer.py --once
python aave_rebalancer.py --once
```

### Reset BASE to current on-chain balance
```bash
python aave_rebalancer.py --reset-base --once
```

---

## Database

State is stored in `treasury.db` (SQLite). Three tables:

| Table | Contents |
|-------|----------|
| `state` | Key-value store: `base_wbtc`, `avg_cost_usd`, `total_wbtc_tracked` |
| `snapshots` | Daily snapshot of collateral, debt, LTV, price, health factor |
| `trades` | Every borrow / swap / supply / repay action |

---

## Security

- **Never commit `.env`** – it contains your private key. `.gitignore` already excludes it.
- Use a dedicated wallet with only the necessary funds.
- Always run with `DRY_RUN=true` first and verify the log output before going live.
- Consider a hardware wallet + `eth-account` signing via Ledger for production use.

---

## Disclaimer

This software is provided **as-is** for educational purposes. DeFi interactions carry smart-contract risk, liquidation risk, and market risk. Use at your own risk.
