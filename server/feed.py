"""
The change feed (design doc section 10): every write adds one dedoom.changes row per audience,
and phones read "everything after seq N" to catch up.
"""
from records import Kind, key_text


def record_change(conn, owner_id: int, kind: Kind, key: tuple) -> dict:
    """Adds the feed rows for one written record. Returns {audience account id: seq}."""
    (seq,) = conn.execute(
        "INSERT INTO dedoom.changes (audience_id, owner_id, tbl, record_key) VALUES (%s, %s, %s, %s) RETURNING seq",
        (owner_id, owner_id, kind.table, key_text(kind, key))).fetchone()
    return {owner_id: seq}
