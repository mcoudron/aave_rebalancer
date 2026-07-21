#!/usr/bin/env python3
"""
Aave V3 wBTC Treasury Manager – Polygon
=========================================
Strategy
--------
1. On startup: read on-chain wBTC collateral balance + current price → set as BASE.
2. Daily loop:
   a. Fetch account data from Aave.
   b. BORROW leg  – if current LTV < TARGET_LTV, borrow enough USDC to reach TARGET_LTV,
      swap USDC → wBTC via Paraswap, supply new wBTC as collateral on Aave.
   c. REPAY leg   – if current wBTC price > weighted average cost AND we hold wBTC above BASE,
      sell a small configurable fraction of the surplus wBTC for USDC and repay part of the debt.
      After repayment the new BASE is set to the current wBTC collateral balance (never below
      the previous BASE).
3. All amounts, trades and decisions are recorded in a local SQLite database.
4. DRY_RUN=true logs every action without sending transactions.
"""

import os
import sys
import json
import time
import sqlite3
import logging
import argparse
from decimal import Decimal
from datetime import datetime, timezone

import requests
from dotenv import load_dotenv
from web3 import Web3
from web3.middleware import geth_poa_middleware
from eth_account import Account

# ─────────────────────────────────────────────────────────────────────────────
# Config / env
# ─────────────────────────────────────────────────────────────────────────────
load_dotenv()

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s",
    handlers=[logging.StreamHandler(sys.stdout)],
)
log = logging.getLogger(__name__)

# ── Wallet ────────────────────────────────────────────────────────────────────
PRIVATE_KEY = os.getenv("PRIVATE_KEY", "")
RPC_URL     = os.getenv("RPC_URL", "https://polygon-rpc.com")
DRY_RUN     = os.getenv("DRY_RUN", "true").lower() == "true"

# ── Polygon token addresses ───────────────────────────────────────────────────
WBTC_ADDRESS = Web3.to_checksum_address(
    os.getenv("WBTC_ADDRESS", "0x1BFD67037B42Cf73acF2047067bd4F2C47D9BfD6")
)
USDC_ADDRESS = Web3.to_checksum_address(
    os.getenv("USDC_ADDRESS", "0x3c499c542cEF5E3811e1192ce70d8cC03d5c3359")  # native USDC
)

# ── Aave V3 Polygon ───────────────────────────────────────────────────────────
AAVE_POOL_ADDRESS   = Web3.to_checksum_address(
    os.getenv("AAVE_POOL", "0x794a61358D6845594F94dc1DB02A252b5b4814aD")
)
AAVE_ORACLE_ADDRESS = Web3.to_checksum_address(
    os.getenv("AAVE_ORACLE", "0xb023e699F5a33916Ea823A16485e259257cA8Bd1")
)

# ── Strategy parameters ───────────────────────────────────────────────────────
TARGET_LTV       = float(os.getenv("TARGET_LTV", "0.10"))       # 10 % – borrow up to here
SELL_FRACTION    = float(os.getenv("SELL_FRACTION", "0.10"))     # fraction of surplus wBTC to sell per repay cycle
SLIPPAGE_PCT     = float(os.getenv("SLIPPAGE_PCT", "1.0"))       # Paraswap slippage %
MIN_BORROW_USDC  = float(os.getenv("MIN_BORROW_USDC", "10.0"))   # ignore tiny borrows (USD)
MIN_SELL_WBTC    = float(os.getenv("MIN_SELL_WBTC", "0.00001"))  # ignore tiny sells (BTC)
DB_PATH          = os.getenv("DB_PATH", "treasury.db")
CHECK_INTERVAL_S = int(os.getenv("CHECK_INTERVAL_S", "86400"))   # 24 h default

# ── Paraswap ──────────────────────────────────────────────────────────────────
PARASWAP_BASE    = "https://apiv5.paraswap.io"
PARASWAP_NETWORK = "137"  # Polygon

# ─────────────────────────────────────────────────────────────────────────────
# Minimal ABIs
# ─────────────────────────────────────────────────────────────────────────────
ERC20_ABI = json.loads("""[
  {"name":"balanceOf","type":"function","stateMutability":"view",
   "inputs":[{"name":"account","type":"address"}],"outputs":[{"name":"","type":"uint256"}]},
  {"name":"decimals","type":"function","stateMutability":"view",
   "inputs":[],"outputs":[{"name":"","type":"uint8"}]},
  {"name":"allowance","type":"function","stateMutability":"view",
   "inputs":[{"name":"owner","type":"address"},{"name":"spender","type":"address"}],
   "outputs":[{"name":"","type":"uint256"}]},
  {"name":"approve","type":"function","stateMutability":"nonpayable",
   "inputs":[{"name":"spender","type":"address"},{"name":"amount","type":"uint256"}],
   "outputs":[{"name":"","type":"bool"}]}
]""")

AAVE_POOL_ABI = json.loads("""[
  {"name":"getUserAccountData","type":"function","stateMutability":"view",
   "inputs":[{"name":"user","type":"address"}],
   "outputs":[
     {"name":"totalCollateralBase","type":"uint256"},
     {"name":"totalDebtBase","type":"uint256"},
     {"name":"availableBorrowsBase","type":"uint256"},
     {"name":"currentLiquidationThreshold","type":"uint256"},
     {"name":"ltv","type":"uint256"},
     {"name":"healthFactor","type":"uint256"}
   ]},
  {"name":"supply","type":"function","stateMutability":"nonpayable",
   "inputs":[
     {"name":"asset","type":"address"},{"name":"amount","type":"uint256"},
     {"name":"onBehalfOf","type":"address"},{"name":"referralCode","type":"uint16"}
   ],"outputs":[]},
  {"name":"borrow","type":"function","stateMutability":"nonpayable",
   "inputs":[
     {"name":"asset","type":"address"},{"name":"amount","type":"uint256"},
     {"name":"interestRateMode","type":"uint256"},{"name":"referralCode","type":"uint16"},
     {"name":"onBehalfOf","type":"address"}
   ],"outputs":[]},
  {"name":"repay","type":"function","stateMutability":"nonpayable",
   "inputs":[
     {"name":"asset","type":"address"},{"name":"amount","type":"uint256"},
     {"name":"interestRateMode","type":"uint256"},{"name":"onBehalfOf","type":"address"}
   ],"outputs":[{"name":"","type":"uint256"}]}
]""")

AAVE_ORACLE_ABI = json.loads("""[
  {"name":"getAssetPrice","type":"function","stateMutability":"view",
   "inputs":[{"name":"asset","type":"address"}],"outputs":[{"name":"","type":"uint256"}]}
]""")

# ─────────────────────────────────────────────────────────────────────────────
# Web3 setup
# ─────────────────────────────────────────────────────────────────────────────

def build_web3() -> Web3:
    w3 = Web3(Web3.HTTPProvider(RPC_URL))
    w3.middleware_onion.inject(geth_poa_middleware, layer=0)
    if not w3.is_connected():
        raise ConnectionError(f"Cannot connect to RPC: {RPC_URL}")
    return w3


def get_account(w3: Web3):
    if not PRIVATE_KEY:
        raise ValueError("PRIVATE_KEY not set in environment")
    acct = Account.from_key(PRIVATE_KEY)
    log.info("Wallet: %s", acct.address)
    return acct

# ─────────────────────────────────────────────────────────────────────────────
# SQLite state
# ─────────────────────────────────────────────────────────────────────────────

def init_db(path: str) -> sqlite3.Connection:
    conn = sqlite3.connect(path)
    c = conn.cursor()
    c.executescript("""
        CREATE TABLE IF NOT EXISTS state (
            key   TEXT PRIMARY KEY,
            value TEXT
        );
        CREATE TABLE IF NOT EXISTS trades (
            id          INTEGER PRIMARY KEY AUTOINCREMENT,
            ts          TEXT,
            action      TEXT,
            token_in    TEXT,
            amount_in   REAL,
            token_out   TEXT,
            amount_out  REAL,
            price_usd   REAL,
            tx_hash     TEXT,
            dry_run     INTEGER
        );
        CREATE TABLE IF NOT EXISTS snapshots (
            id               INTEGER PRIMARY KEY AUTOINCREMENT,
            ts               TEXT,
            wbtc_collateral  REAL,
            usdc_debt        REAL,
            ltv              REAL,
            wbtc_price_usd   REAL,
            avg_cost_usd     REAL,
            base_wbtc        REAL,
            health_factor    REAL
        );
    """)
    conn.commit()
    return conn


def db_get(conn: sqlite3.Connection, key: str, default=None):
    row = conn.execute("SELECT value FROM state WHERE key=?", (key,)).fetchone()
    return row[0] if row else default


def db_set(conn: sqlite3.Connection, key: str, value):
    conn.execute("INSERT OR REPLACE INTO state (key,value) VALUES (?,?)", (key, str(value)))
    conn.commit()


def log_trade(conn, action, token_in, amount_in, token_out, amount_out, price_usd, tx_hash=""):
    conn.execute(
        "INSERT INTO trades (ts,action,token_in,amount_in,token_out,amount_out,price_usd,tx_hash,dry_run) "
        "VALUES (?,?,?,?,?,?,?,?,?)",
        (datetime.now(timezone.utc).isoformat(), action,
         token_in, amount_in, token_out, amount_out, price_usd, tx_hash, int(DRY_RUN)),
    )
    conn.commit()


def log_snapshot(conn, wbtc_col, usdc_debt, ltv, wbtc_price, avg_cost, base_wbtc, hf):
    conn.execute(
        "INSERT INTO snapshots (ts,wbtc_collateral,usdc_debt,ltv,wbtc_price_usd,avg_cost_usd,base_wbtc,health_factor) "
        "VALUES (?,?,?,?,?,?,?,?)",
        (datetime.now(timezone.utc).isoformat(), wbtc_col, usdc_debt, ltv, wbtc_price, avg_cost, base_wbtc, hf),
    )
    conn.commit()

# ─────────────────────────────────────────────────────────────────────────────
# Price helpers
# ─────────────────────────────────────────────────────────────────────────────

def get_wbtc_price_usd(w3: Web3) -> float:
    """Read wBTC price from Aave's on-chain oracle (returns price in USD with 8 decimals)."""
    oracle = w3.eth.contract(address=AAVE_ORACLE_ADDRESS, abi=AAVE_ORACLE_ABI)
    raw = oracle.functions.getAssetPrice(WBTC_ADDRESS).call()
    return raw / 1e8


def get_usdc_price_usd(w3: Web3) -> float:
    oracle = w3.eth.contract(address=AAVE_ORACLE_ADDRESS, abi=AAVE_ORACLE_ABI)
    raw = oracle.functions.getAssetPrice(USDC_ADDRESS).call()
    return raw / 1e8

# ─────────────────────────────────────────────────────────────────────────────
# Aave helpers
# ─────────────────────────────────────────────────────────────────────────────

def get_aave_account(w3: Web3, address: str) -> dict:
    """Return account data from Aave pool (all Base values are in USD with 8 decimals)."""
    pool = w3.eth.contract(address=AAVE_POOL_ADDRESS, abi=AAVE_POOL_ABI)
    (col, debt, avail, liq_thresh, ltv_raw, hf_raw) = pool.functions.getUserAccountData(address).call()
    return {
        "total_collateral_usd": col / 1e8,
        "total_debt_usd":       debt / 1e8,
        "available_borrows_usd": avail / 1e8,
        "ltv":                  (debt / col) if col > 0 else 0.0,
        "health_factor":        hf_raw / 1e18,
    }

# ─────────────────────────────────────────────────────────────────────────────
# Token helpers
# ─────────────────────────────────────────────────────────────────────────────

def token_balance(w3: Web3, token_addr: str, wallet: str) -> tuple[float, int]:
    """Return (human-readable balance, decimals)."""
    tok = w3.eth.contract(address=token_addr, abi=ERC20_ABI)
    dec = tok.functions.decimals().call()
    raw = tok.functions.balanceOf(wallet).call()
    return raw / 10**dec, dec


def ensure_approval(w3, acct, token_addr: str, spender: str, amount_raw: int):
    tok = w3.eth.contract(address=token_addr, abi=ERC20_ABI)
    allowance = tok.functions.allowance(acct.address, spender).call()
    if allowance >= amount_raw:
        return
    log.info("Approving %s for %s …", token_addr, spender)
    if DRY_RUN:
        log.info("[DRY-RUN] Would approve")
        return
    nonce = w3.eth.get_transaction_count(acct.address)
    gas_price = w3.eth.gas_price
    tx = tok.functions.approve(spender, 2**256 - 1).build_transaction({
        "from": acct.address, "nonce": nonce, "gasPrice": gas_price,
    })
    tx["gas"] = w3.eth.estimate_gas(tx)
    signed = acct.sign_transaction(tx)
    h = w3.eth.send_raw_transaction(signed.rawTransaction)
    log.info("Approval tx: %s", h.hex())
    w3.eth.wait_for_transaction_receipt(h, timeout=180)

# ─────────────────────────────────────────────────────────────────────────────
# Paraswap swap
# ─────────────────────────────────────────────────────────────────────────────

def paraswap_get_route(src_token: str, dst_token: str, src_amount_raw: int,
                       src_dec: int, dst_dec: int, user_addr: str) -> dict:
    url = f"{PARASWAP_BASE}/prices"
    params = {
        "srcToken":    src_token,
        "destToken":   dst_token,
        "srcDecimals": src_dec,
        "destDecimals": dst_dec,
        "amount":      str(src_amount_raw),
        "side":        "SELL",
        "network":     PARASWAP_NETWORK,
        "userAddress": user_addr,
    }
    r = requests.get(url, params=params, timeout=30)
    r.raise_for_status()
    data = r.json()
    if "priceRoute" not in data:
        raise RuntimeError(f"Paraswap price error: {data}")
    return data["priceRoute"]


def paraswap_build_tx(price_route: dict, src_amount_raw: int, min_dest_raw: int,
                      user_addr: str, deadline: int = 0) -> dict:
    url = f"{PARASWAP_BASE}/transactions/{PARASWAP_NETWORK}"
    slippage_bps = int(SLIPPAGE_PCT * 100)  # e.g. 1% → 100 bps
    body = {
        "srcToken":        price_route["srcToken"],
        "destToken":       price_route["destToken"],
        "srcAmount":       str(src_amount_raw),
        "destAmount":      str(min_dest_raw),
        "priceRoute":      price_route,
        "userAddress":     user_addr,
        "slippage":        slippage_bps,
        "txOrigin":        user_addr,
    }
    r = requests.post(url, json=body, timeout=30)
    r.raise_for_status()
    return r.json()


def execute_paraswap_swap(w3: Web3, acct, src_token: str, dst_token: str,
                          src_amount_human: float, src_dec: int, dst_dec: int,
                          label: str) -> tuple[str, float]:
    """
    Swap src_token → dst_token via Paraswap.
    Returns (tx_hash_hex, dest_amount_human) or ("dry-run", estimated_dest).
    """
    src_raw = int(src_amount_human * 10**src_dec)
    log.info("[%s] Paraswap quote %s → %s, amount=%s", label, src_token, dst_token, src_amount_human)

    route = paraswap_get_route(src_token, dst_token, src_raw, src_dec, dst_dec, acct.address)
    dest_raw = int(route["destAmount"])
    dest_human = dest_raw / 10**dst_dec
    slippage_factor = 1 - SLIPPAGE_PCT / 100
    min_dest_raw = int(dest_raw * slippage_factor)

    log.info("[%s] Expected output: %.8f (min after slippage: %.8f)",
             label, dest_human, min_dest_raw / 10**dst_dec)

    if DRY_RUN:
        log.info("[DRY-RUN] Would swap %s → %s (estimated out: %.8f)", src_token, dst_token, dest_human)
        return "dry-run", dest_human

    # Approve Paraswap TokenTransferProxy
    proxy = route.get("tokenTransferProxy") or route.get("contractAddress")
    if not proxy:
        raise RuntimeError("Cannot determine Paraswap proxy address")
    ensure_approval(w3, acct, src_token, proxy, src_raw)

    tx_params = paraswap_build_tx(route, src_raw, min_dest_raw, acct.address)
    nonce = w3.eth.get_transaction_count(acct.address)
    gas_price = w3.eth.gas_price

    tx = {
        "from":     acct.address,
        "to":       Web3.to_checksum_address(tx_params["to"]),
        "data":     tx_params["data"],
        "value":    int(tx_params.get("value", 0)),
        "nonce":    nonce,
        "gasPrice": gas_price,
        "chainId":  137,
    }
    tx["gas"] = int(w3.eth.estimate_gas(tx) * 1.2)

    signed = acct.sign_transaction(tx)
    h = w3.eth.send_raw_transaction(signed.rawTransaction)
    log.info("[%s] Swap tx: %s", label, h.hex())
    w3.eth.wait_for_transaction_receipt(h, timeout=300)
    return h.hex(), dest_human

# ─────────────────────────────────────────────────────────────────────────────
# Aave supply / borrow / repay
# ─────────────────────────────────────────────────────────────────────────────

def aave_supply(w3: Web3, acct, token_addr: str, amount_raw: int) -> str:
    log.info("Aave supply %s raw=%d", token_addr, amount_raw)
    if DRY_RUN:
        log.info("[DRY-RUN] Would supply to Aave")
        return "dry-run"
    ensure_approval(w3, acct, token_addr, AAVE_POOL_ADDRESS, amount_raw)
    pool = w3.eth.contract(address=AAVE_POOL_ADDRESS, abi=AAVE_POOL_ABI)
    nonce = w3.eth.get_transaction_count(acct.address)
    tx = pool.functions.supply(token_addr, amount_raw, acct.address, 0).build_transaction({
        "from": acct.address, "nonce": nonce, "gasPrice": w3.eth.gas_price,
    })
    tx["gas"] = int(w3.eth.estimate_gas(tx) * 1.2)
    signed = acct.sign_transaction(tx)
    h = w3.eth.send_raw_transaction(signed.rawTransaction)
    log.info("Supply tx: %s", h.hex())
    w3.eth.wait_for_transaction_receipt(h, timeout=300)
    return h.hex()


def aave_borrow(w3: Web3, acct, token_addr: str, amount_raw: int,
                interest_rate_mode: int = 2) -> str:
    """interest_rate_mode: 1=stable, 2=variable"""
    log.info("Aave borrow %s raw=%d", token_addr, amount_raw)
    if DRY_RUN:
        log.info("[DRY-RUN] Would borrow from Aave")
        return "dry-run"
    pool = w3.eth.contract(address=AAVE_POOL_ADDRESS, abi=AAVE_POOL_ABI)
    nonce = w3.eth.get_transaction_count(acct.address)
    tx = pool.functions.borrow(token_addr, amount_raw, interest_rate_mode, 0, acct.address).build_transaction({
        "from": acct.address, "nonce": nonce, "gasPrice": w3.eth.gas_price,
    })
    tx["gas"] = int(w3.eth.estimate_gas(tx) * 1.2)
    signed = acct.sign_transaction(tx)
    h = w3.eth.send_raw_transaction(signed.rawTransaction)
    log.info("Borrow tx: %s", h.hex())
    w3.eth.wait_for_transaction_receipt(h, timeout=300)
    return h.hex()


def aave_repay(w3: Web3, acct, token_addr: str, amount_raw: int,
               interest_rate_mode: int = 2) -> str:
    log.info("Aave repay %s raw=%d", token_addr, amount_raw)
    if DRY_RUN:
        log.info("[DRY-RUN] Would repay Aave")
        return "dry-run"
    ensure_approval(w3, acct, token_addr, AAVE_POOL_ADDRESS, amount_raw)
    pool = w3.eth.contract(address=AAVE_POOL_ADDRESS, abi=AAVE_POOL_ABI)
    nonce = w3.eth.get_transaction_count(acct.address)
    tx = pool.functions.repay(token_addr, amount_raw, interest_rate_mode, acct.address).build_transaction({
        "from": acct.address, "nonce": nonce, "gasPrice": w3.eth.gas_price,
    })
    tx["gas"] = int(w3.eth.estimate_gas(tx) * 1.2)
    signed = acct.sign_transaction(tx)
    h = w3.eth.send_raw_transaction(signed.rawTransaction)
    log.info("Repay tx: %s", h.hex())
    w3.eth.wait_for_transaction_receipt(h, timeout=300)
    return h.hex()

# ─────────────────────────────────────────────────────────────────────────────
# aToken balance (= wBTC collateral on Aave)
# ─────────────────────────────────────────────────────────────────────────────

AWBTC_ADDRESS = Web3.to_checksum_address(
    os.getenv("AWBTC_ADDRESS", "0x078f358208685046a11C85e8ad32895DED33A249")
)


def get_wbtc_collateral(w3: Web3, wallet: str) -> float:
    """aToken balance == collateral supplied."""
    bal, _ = token_balance(w3, AWBTC_ADDRESS, wallet)
    return bal

# ─────────────────────────────────────────────────────────────────────────────
# Weighted average cost tracker
# ─────────────────────────────────────────────────────────────────────────────

def update_avg_cost(conn: sqlite3.Connection, prev_qty: float, prev_avg: float,
                    new_qty: float, new_price: float) -> float:
    """Compute new weighted average cost after acquiring new_qty at new_price."""
    total_qty  = prev_qty + new_qty
    total_cost = prev_qty * prev_avg + new_qty * new_price
    new_avg    = total_cost / total_qty if total_qty > 0 else new_price
    db_set(conn, "avg_cost_usd", new_avg)
    db_set(conn, "total_wbtc_tracked", total_qty)
    return new_avg

# ─────────────────────────────────────────────────────────────────────────────
# Startup bootstrap
# ─────────────────────────────────────────────────────────────────────────────

def bootstrap(w3: Web3, acct, conn: sqlite3.Connection):
    """
    On first run (or reset): read on-chain wBTC collateral and set it as BASE
    at the current market price. This is the floor we never go below.
    """
    wbtc_col = get_wbtc_collateral(w3, acct.address)
    price    = get_wbtc_price_usd(w3)
    log.info("Bootstrap – wBTC collateral: %.8f @ $%.2f", wbtc_col, price)

    db_set(conn, "base_wbtc",         wbtc_col)
    db_set(conn, "avg_cost_usd",      price)
    db_set(conn, "total_wbtc_tracked", wbtc_col)
    db_set(conn, "bootstrapped",      "1")
    log.info("BASE wBTC set to %.8f | avg cost $%.2f", wbtc_col, price)

# ─────────────────────────────────────────────────────────────────────────────
# Main strategy cycle
# ─────────────────────────────────────────────────────────────────────────────

def run_cycle(w3: Web3, acct, conn: sqlite3.Connection):
    log.info("═" * 60)
    log.info("Cycle start: %s", datetime.now(timezone.utc).isoformat())

    # ── 0. Fetch state ────────────────────────────────────────────────────────
    aave  = get_aave_account(w3, acct.address)
    price = get_wbtc_price_usd(w3)

    wbtc_col   = get_wbtc_collateral(w3, acct.address)
    base_wbtc  = float(db_get(conn, "base_wbtc",  wbtc_col))
    avg_cost   = float(db_get(conn, "avg_cost_usd", price))
    tracked    = float(db_get(conn, "total_wbtc_tracked", wbtc_col))

    col_usd    = aave["total_collateral_usd"]
    debt_usd   = aave["total_debt_usd"]
    curr_ltv   = aave["ltv"]
    hf         = aave["health_factor"]

    log.info("wBTC collateral : %.8f BTC  (base=%.8f)", wbtc_col, base_wbtc)
    log.info("Collateral USD  : $%.2f  |  Debt USD: $%.2f", col_usd, debt_usd)
    log.info("LTV             : %.2f%%  (target ≤ %.2f%%)", curr_ltv * 100, TARGET_LTV * 100)
    log.info("Health Factor   : %.4f", hf)
    log.info("wBTC price      : $%.2f  |  avg cost: $%.2f", price, avg_cost)

    log_snapshot(conn, wbtc_col, debt_usd, curr_ltv, price, avg_cost, base_wbtc, hf)

    # ── 1. BORROW leg: buy more wBTC if LTV is below target ──────────────────
    if curr_ltv < TARGET_LTV and col_usd > 0:
        target_debt_usd = col_usd * TARGET_LTV
        borrow_usd      = target_debt_usd - debt_usd

        if borrow_usd >= MIN_BORROW_USDC:
            log.info("LTV below target – borrowing $%.2f USDC", borrow_usd)

            # Borrow USDC
            usdc_dec    = 6
            borrow_raw  = int(borrow_usd * 10**usdc_dec)
            tx1 = aave_borrow(w3, acct, USDC_ADDRESS, borrow_raw)
            log_trade(conn, "borrow", "AAVE", borrow_usd, "USDC", borrow_usd, 1.0, tx1)

            # Swap USDC → wBTC
            wbtc_dec = 8
            tx2, wbtc_received = execute_paraswap_swap(
                w3, acct,
                USDC_ADDRESS, WBTC_ADDRESS,
                borrow_usd, usdc_dec, wbtc_dec,
                "USDC→wBTC",
            )
            log_trade(conn, "swap_in", "USDC", borrow_usd, "WBTC", wbtc_received, price, tx2)

            # Supply new wBTC to Aave
            wbtc_raw = int(wbtc_received * 10**wbtc_dec)
            tx3 = aave_supply(w3, acct, WBTC_ADDRESS, wbtc_raw)
            log_trade(conn, "supply", "WBTC", wbtc_received, "aWBTC", wbtc_received, price, tx3)

            # Update average cost
            avg_cost = update_avg_cost(conn, tracked, avg_cost, wbtc_received, price)
            tracked += wbtc_received
            log.info("New avg cost: $%.2f | total tracked: %.8f BTC", avg_cost, tracked)
        else:
            log.info("Borrow amount ($%.2f) below minimum ($%.2f) – skip borrow leg",
                     borrow_usd, MIN_BORROW_USDC)
    else:
        log.info("LTV (%.2f%%) ≥ target (%.2f%%) – skip borrow leg",
                 curr_ltv * 100, TARGET_LTV * 100)

    # ── 2. REPAY leg: sell surplus wBTC if price > avg cost ──────────────────
    # Refresh state after potential borrow/supply
    wbtc_col  = get_wbtc_collateral(w3, acct.address)
    aave      = get_aave_account(w3, acct.address)
    debt_usd  = aave["total_debt_usd"]

    surplus_wbtc = wbtc_col - base_wbtc
    log.info("Surplus wBTC above BASE: %.8f", surplus_wbtc)

    if price > avg_cost and surplus_wbtc > 0 and debt_usd > 0:
        # Sell only a fraction of surplus; never dip below base
        sell_wbtc = surplus_wbtc * SELL_FRACTION
        sell_wbtc = min(sell_wbtc, surplus_wbtc)  # safety cap

        if sell_wbtc >= MIN_SELL_WBTC:
            log.info("Price ($%.2f) > avg cost ($%.2f) – selling %.8f wBTC to repay",
                     price, avg_cost, sell_wbtc)

            # We withdraw from Aave first by simply swapping the aToken-equivalent
            # In practice the user withdraws wBTC, then swaps to USDC, then repays.
            # Here we sell collateral: withdraw → swap → repay.

            # Withdraw wBTC from Aave  (we need a withdraw ABI entry)
            # For simplicity we swap the wallet wBTC if available, otherwise log that
            # a manual withdraw step is needed.
            wbtc_wallet, wbtc_dec = token_balance(w3, WBTC_ADDRESS, acct.address)

            if wbtc_wallet >= sell_wbtc * 0.99:
                usdc_dec = 6
                tx4, usdc_received = execute_paraswap_swap(
                    w3, acct,
                    WBTC_ADDRESS, USDC_ADDRESS,
                    sell_wbtc, wbtc_dec, usdc_dec,
                    "wBTC→USDC",
                )
                log_trade(conn, "swap_out", "WBTC", sell_wbtc, "USDC", usdc_received, price, tx4)

                # Repay USDC
                repay_raw = int(usdc_received * 10**usdc_dec)
                tx5 = aave_repay(w3, acct, USDC_ADDRESS, repay_raw)
                log_trade(conn, "repay", "USDC", usdc_received, "AAVE", usdc_received, 1.0, tx5)

                # Update base: new base = current collateral (never go below old base)
                new_wbtc_col = get_wbtc_collateral(w3, acct.address)
                new_base     = max(base_wbtc, new_wbtc_col)
                db_set(conn, "base_wbtc", new_base)
                log.info("New BASE wBTC: %.8f", new_base)
            else:
                log.warning(
                    "Wallet wBTC (%.8f) insufficient to sell %.8f – "
                    "withdraw collateral from Aave manually first or reduce SELL_FRACTION.",
                    wbtc_wallet, sell_wbtc,
                )
        else:
            log.info("Sell amount (%.8f wBTC) below minimum (%.8f) – skip repay leg",
                     sell_wbtc, MIN_SELL_WBTC)
    else:
        if price <= avg_cost:
            log.info("Price ($%.2f) ≤ avg cost ($%.2f) – skip repay leg", price, avg_cost)
        elif surplus_wbtc <= 0:
            log.info("No surplus wBTC above BASE – skip repay leg")
        else:
            log.info("No debt to repay – skip repay leg")

    log.info("Cycle complete.")

# ─────────────────────────────────────────────────────────────────────────────
# Entry point
# ─────────────────────────────────────────────────────────────────────────────

def main():
    parser = argparse.ArgumentParser(description="Aave V3 wBTC Treasury Manager")
    parser.add_argument("--once", action="store_true",
                        help="Run one cycle then exit (useful for cron)")
    parser.add_argument("--reset-base", action="store_true",
                        help="Re-bootstrap BASE from current on-chain balance")
    args = parser.parse_args()

    if DRY_RUN:
        log.warning("⚠  DRY-RUN mode – no transactions will be sent")

    w3   = build_web3()
    acct = get_account(w3)
    conn = init_db(DB_PATH)

    bootstrapped = db_get(conn, "bootstrapped", "0")
    if bootstrapped == "0" or args.reset_base:
        bootstrap(w3, acct, conn)

    if args.once:
        run_cycle(w3, acct, conn)
    else:
        log.info("Starting continuous loop (interval %ds) …", CHECK_INTERVAL_S)
        while True:
            try:
                run_cycle(w3, acct, conn)
            except Exception as exc:
                log.exception("Cycle failed: %s", exc)
            log.info("Sleeping %d s …", CHECK_INTERVAL_S)
            time.sleep(CHECK_INTERVAL_S)


if __name__ == "__main__":
    main()
