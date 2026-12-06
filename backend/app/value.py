"""Compare model probabilities with bookmaker odds."""
from __future__ import annotations

KEYS = (('H', 'home', '1'), ('D', 'draw', 'X'), ('A', 'away', '2'))


def implied_probabilities(odds: dict) -> tuple[float, float, float]:
    """Bookmaker probabilities with the margin removed (proportional method)."""
    inv = [1 / odds[k] for k, _, _ in KEYS]
    s = sum(inv)
    return tuple(x / s for x in inv)


def pool(model: tuple, market: tuple, weight: float) -> tuple:
    """Log-linear pooling: weight=1 pure model, weight=0 pure market."""
    if weight >= 1:
        return tuple(model)
    raw = [max(p, 1e-9) ** weight * max(q, 1e-9) ** (1 - weight) for p, q in zip(model, market)]
    s = sum(raw)
    return tuple(x / s for x in raw)


def margin(odds: dict) -> float:
    return sum(1 / odds[k] for k, _, _ in KEYS) - 1


def kelly_fraction(p: float, o: float) -> float:
    b = o - 1
    return max(0.0, (p * o - 1) / b) if b > 0 else 0.0


def assess(probs: dict, odds: dict | None, *, min_edge: float = 0.05, max_odds: float = 6.0,
           kelly_scale: float = 0.25, max_stake: float = 0.02, enabled: bool = True, gate_reason: str = ''):
    """Return a per-outcome comparison and an overall recommendation.

    Stakes are quarter-Kelly capped at 2% of bankroll: conservative on purpose.
    """
    if not odds:
        return {'status': 'no_odds', 'message': 'Bu maç için bahis oranı yok; değer analizi yapılamadı.'}
    mkt = implied_probabilities(odds)
    rows = []
    for (k, name, label), q in zip(KEYS, mkt):
        p, o = probs[name], odds[k]
        ev = p * o - 1
        stake = min(max_stake, kelly_scale * kelly_fraction(p, o))
        rows.append({'outcome': label, 'model_probability': round(p, 4), 'market_probability': round(q, 4),
                     'odds': o, 'fair_odds': round(1 / p, 2) if p > 0 else None,
                     'expected_value': round(ev, 4),
                     'value': bool(ev > min_edge and o <= max_odds),
                     'suggested_stake_pct': round(stake * 100, 2) if ev > min_edge and o <= max_odds else 0.0})
    picks = [r for r in rows if r['value']]
    best = max(picks, key=lambda r: r['expected_value']) if picks else None
    if not enabled:
        for r in rows:
            r['value'] = False
            r['suggested_stake_pct'] = 0.0
        return {'status': 'ok', 'recommendations_enabled': False, 'bookmaker_margin': round(margin(odds), 4),
                'outcomes': rows, 'recommendation': None,
                'message': gate_reason or 'Bu ligde model geçmiş testte piyasayı yenemedi; öneri verilmiyor. Tablo yalnızca bilgi amaçlıdır.',
                'rule': 'Öneriler yalnızca geçmiş testte pozitif getiri ve pozitif kapanış oranı farkı olan liglerde açılır.'}
    return {'status': 'ok', 'recommendations_enabled': True, 'bookmaker_margin': round(margin(odds), 4), 'outcomes': rows,
            'recommendation': ({'outcome': best['outcome'], 'odds': best['odds'],
                                'expected_value': best['expected_value'], 'stake_pct': best['suggested_stake_pct']}
                               if best else None),
            'message': ('Model bu oranda değer görüyor.' if best else
                        'Model ile piyasa arasında anlamlı fark yok, bu maç için oynamamak daha iyi.'),
            'rule': f'Beklenen değer > {min_edge:.0%}, oran ≤ {max_odds}, çeyrek-Kelly, en fazla %{max_stake * 100:.0f}'}
