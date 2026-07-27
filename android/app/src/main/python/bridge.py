"""
bridge.py – thin adapter between the Android (Kotlin) UI and the UNCHANGED
aave_rebalancer.py strategy module.

Design goals
------------
* The core strategy logic in aave_rebalancer.py is NOT modified. All of its
  behaviour (bootstrap, borrow leg, swap, supply, repay leg, BASE handling,
  average-cost tracking, dry-run, SQLite state) is preserved exactly.
* Configuration on Android cannot come from a shell `.env` / argparse, so the
  Kotlin layer passes a config dict here. We push those values into
  os.environ and then (re)import aave_rebalancer so its module-level
  constants pick them up – identical to how running the CLI with a .env would
  behave.
* stdout/stderr and the logger are captured to a string and returned so the
  app can display the exact same log output the CLI produces.
"""

import os
import io
import sys
import json
import logging
import importlib
import contextlib


def _apply_env(config: dict):
    """Push UI config values into the process environment."""
    for key, value in config.items():
        if value is None:
            continue
        os.environ[str(key)] = str(value)


def _load_module():
    """
    Import (or reload) the unmodified aave_rebalancer module so that its
    module-level constants are re-evaluated against the current os.environ.
    """
    import aave_rebalancer as ar
    importlib.reload(ar)
    return ar


@contextlib.contextmanager
def _capture(ar):
    """Capture logging + stdout/stderr into a single buffer."""
    buf = io.StringIO()

    handler = logging.StreamHandler(buf)
    handler.setFormatter(logging.Formatter("%(asctime)s [%(levelname)s] %(message)s"))
    ar.log.addHandler(handler)

    old_out, old_err = sys.stdout, sys.stderr
    sys.stdout = buf
    sys.stderr = buf
    try:
        yield buf
    finally:
        sys.stdout, sys.stderr = old_out, old_err
        ar.log.removeHandler(handler)


def _prepare(config: dict):
    """Apply env, load module, open web3 + account + db. Returns (ar, w3, acct, conn)."""
    _apply_env(config)
    ar = _load_module()
    w3 = ar.build_web3()
    acct = ar.get_account(w3)
    conn = ar.init_db(ar.DB_PATH)
    return ar, w3, acct, conn


# ─────────────────────────────────────────────────────────────────────────────
# Public API called from Kotlin
# ─────────────────────────────────────────────────────────────────────────────

def run_once(config_json: str) -> str:
    """
    Run exactly ONE strategy cycle (equivalent to `python aave_rebalancer.py --once`).
    Returns captured log output as a string.
    """
    config = json.loads(config_json)
    try:
        ar, w3, acct, conn = _prepare(config)
    except Exception as exc:  # connection / key errors before capture starts
        return f"[ERROR] Setup failed: {exc}"

    with _capture(ar) as buf:
        try:
            if ar.db_get(conn, "bootstrapped", "0") == "0":
                ar.bootstrap(w3, acct, conn)
            ar.run_cycle(w3, acct, conn)
        except Exception as exc:
            ar.log.exception("Cycle failed: %s", exc)
        return buf.getvalue()


def reset_base(config_json: str) -> str:
    """
    Re-bootstrap BASE from the current on-chain balance
    (equivalent to `python aave_rebalancer.py --reset-base --once`).
    """
    config = json.loads(config_json)
    try:
        ar, w3, acct, conn = _prepare(config)
    except Exception as exc:
        return f"[ERROR] Setup failed: {exc}"

    with _capture(ar) as buf:
        try:
            ar.bootstrap(w3, acct, conn)
            ar.run_cycle(w3, acct, conn)
        except Exception as exc:
            ar.log.exception("Reset-base run failed: %s", exc)
        return buf.getvalue()


def get_status(config_json: str) -> str:
    """
    Read-only snapshot of the treasury (no transactions, safe in any mode).
    Returns a JSON string with the current figures for the status card.
    """
    config = json.loads(config_json)
    try:
        ar, w3, acct, conn = _prepare(config)

        aave = ar.get_aave_account(w3, acct.address)
        price = ar.get_wbtc_price_usd(w3)
        wbtc_col = ar.get_wbtc_collateral(w3, acct.address)
        base_wbtc = float(ar.db_get(conn, "base_wbtc", wbtc_col))
        avg_cost = float(ar.db_get(conn, "avg_cost_usd", price))

        result = {
            "ok": True,
            "wallet": acct.address,
            "wbtc_collateral": wbtc_col,
            "base_wbtc": base_wbtc,
            "surplus_wbtc": wbtc_col - base_wbtc,
            "collateral_usd": aave["total_collateral_usd"],
            "debt_usd": aave["total_debt_usd"],
            "ltv": aave["ltv"],
            "target_ltv": ar.TARGET_LTV,
            "health_factor": aave["health_factor"],
            "wbtc_price_usd": price,
            "avg_cost_usd": avg_cost,
            "in_profit": price > avg_cost,
            "dry_run": ar.DRY_RUN,
        }
        return json.dumps(result)
    except Exception as exc:
        return json.dumps({"ok": False, "error": str(exc)})


def get_trade_history(config_json: str, limit: int = 50) -> str:
    """Return recent rows from the trades table as a JSON list."""
    config = json.loads(config_json)
    try:
        _apply_env(config)
        ar = _load_module()
        conn = ar.init_db(ar.DB_PATH)
        rows = conn.execute(
            "SELECT ts, action, token_in, amount_in, token_out, amount_out, price_usd, tx_hash, dry_run "
            "FROM trades ORDER BY id DESC LIMIT ?",
            (int(limit),),
        ).fetchall()
        cols = ["ts", "action", "token_in", "amount_in", "token_out",
                "amount_out", "price_usd", "tx_hash", "dry_run"]
        return json.dumps([dict(zip(cols, r)) for r in rows])
    except Exception as exc:
        return json.dumps({"ok": False, "error": str(exc)})
