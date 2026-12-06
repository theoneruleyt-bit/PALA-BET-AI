"""Honest walk-forward evaluation.

For every match in the test window the model is refitted using ONLY matches
played before it (refit at most every `refit_days`). We then compare:
  * pure model vs. a naive baseline (league home/draw/away frequencies so far)
  * pure model, market-blended model and the bookmakers' implied probabilities
  * a flat-stake value-bet simulation using the blended probabilities:
    bet 1 unit when p * odds - 1 > `min_edge`. Settled at the pre-match
    average odds; closing-line value is measured against the average closing odds.
"""
from __future__ import annotations

import math
from datetime import timedelta

from . import dixon_coles as dc
from .value import implied_probabilities, pool

KEYS = ('H', 'D', 'A')


def _outcome(m):
    return 0 if m['hg'] > m['ag'] else (1 if m['hg'] == m['ag'] else 2)


def _logloss(p, o):
    return -math.log(max(p[o], 1e-12))


def _brier(p, o):
    return sum((p[k] - (k == o)) ** 2 for k in range(3))


def run(matches, *, test_from, refit_days=7, min_edge=0.05, max_odds=6.0, min_train=150,
        half_life=dc.HALF_LIFE_DAYS, blend=1.0, shots_mix=0.0):
    """blend = weight of the model in the log-linear pool with the market (1 = pure model)."""
    matches = sorted(matches, key=lambda m: m['date'])
    test = [m for m in matches if m['date'] >= test_from]
    model, fitted_on, base = None, None, None
    rows = []
    for m in test:
        if model is None or (m['date'] - fitted_on) >= timedelta(days=refit_days):
            prior = [x for x in matches if x['date'] < m['date']]
            if len(prior) < min_train:
                continue
            model, fitted_on = dc.fit(prior, m['date'], half_life=half_life, shots_mix=shots_mix), m['date']
            hist = [_outcome(x) for x in prior[-760:]]
            base = tuple(hist.count(k) / len(hist) for k in range(3))
        mk = dc.markets_from_matrix(model.score_matrix(m['home'], m['away']))
        p = (mk['1x2']['home'], mk['1x2']['draw'], mk['1x2']['away'])
        row = {'m': m, 'p': p, 'base': base, 'over25': mk['goal_lines']['2.5']['over']}
        if m.get('odds'):
            row['mkt'] = implied_probabilities(m['odds'])
            row['blend'] = pool(p, row['mkt'], blend)
        rows.append(row)
    out = summarise(rows, min_edge=min_edge, max_odds=max_odds)
    out['config'] = {'blend': blend, 'shots_mix': shots_mix, 'half_life': half_life, 'min_edge': min_edge}
    return out


def _calibration(rows, bins=10):
    buckets = [[0, 0.0, 0.0] for _ in range(bins)]
    for r in rows:
        o = _outcome(r['m'])
        for k in range(3):
            b = min(int(r['p'][k] * bins), bins - 1)
            buckets[b][0] += 1
            buckets[b][1] += r['p'][k]
            buckets[b][2] += (k == o)
    return [{'range': f'{i / bins:.1f}-{(i + 1) / bins:.1f}', 'n': n,
             'predicted': round(s / n, 3), 'observed': round(h / n, 3)}
            for i, (n, s, h) in enumerate(buckets) if n >= 20]


def _metrics(rows, key):
    n = len(rows)
    return {'log_loss': round(sum(_logloss(r[key], _outcome(r['m'])) for r in rows) / n, 4),
            'brier': round(sum(_brier(r[key], _outcome(r['m'])) for r in rows) / n, 4),
            'accuracy': round(sum(max(range(3), key=lambda k: r[key][k]) == _outcome(r['m']) for r in rows) / n, 4)}


def summarise(rows, *, min_edge=0.05, max_odds=6.0):
    if not rows:
        return {'evaluated_matches': 0}
    n = len(rows)
    out = {'evaluated_matches': n,
           'period': {'from': rows[0]['m']['date'].date().isoformat(), 'to': rows[-1]['m']['date'].date().isoformat()},
           'model': _metrics(rows, 'p'), 'baseline_frequencies': _metrics(rows, 'base')}
    with_odds = [r for r in rows if 'mkt' in r]
    if with_odds:
        out['market_comparison'] = {
            'model': _metrics(with_odds, 'p'), 'blended': _metrics(with_odds, 'blend'),
            'market': _metrics(with_odds, 'mkt'), 'matches_with_odds': len(with_odds),
            'note': 'Lower log-loss is better. Beating the market here is rare and meaningful.'}
        out['value_betting'] = simulate_bets(with_odds, min_edge=min_edge, max_odds=max_odds)
    out['calibration'] = _calibration(rows)
    out['over25'] = {
        'accuracy': round(sum((r['over25'] > .5) == (r['m']['hg'] + r['m']['ag'] > 2.5) for r in rows) / n, 4),
        'log_loss': round(sum(-math.log(max(r['over25'] if r['m']['hg'] + r['m']['ag'] > 2.5 else 1 - r['over25'], 1e-12))
                              for r in rows) / n, 4)}
    return out


def simulate_bets(rows, *, min_edge=0.05, max_odds=6.0, key='blend'):
    bets = []
    for r in rows:
        odds = r['m']['odds']
        best = None
        for k in range(3):
            o = odds[KEYS[k]]
            ev = r[key][k] * o - 1
            if ev > min_edge and o <= max_odds and (best is None or ev > best[1]):
                best = (k, ev, o)
        if best:
            k, ev, o = best
            close = (r['m'].get('odds_close') or {}).get(KEYS[k])
            bets.append({'won': _outcome(r['m']) == k, 'odds': o, 'ev': ev, 'close': close})
    if not bets:
        return {'bets': 0, 'note': 'Bu ayarlarla hiç bahis koşulu oluşmadı.'}
    returns = [(b['odds'] - 1) if b['won'] else -1.0 for b in bets]
    profit = sum(returns)
    mean = profit / len(bets)
    var = sum((x - mean) ** 2 for x in returns) / max(len(bets) - 1, 1)
    half = 1.96 * math.sqrt(var / len(bets))
    with_close = [b for b in bets if b['close']]
    clv = (sum(b['odds'] / b['close'] - 1 for b in with_close) / len(with_close)) if with_close else None
    return {'bets': len(bets), 'win_rate': round(sum(b['won'] for b in bets) / len(bets), 4),
            'avg_odds': round(sum(b['odds'] for b in bets) / len(bets), 3),
            'profit_units': round(profit, 2), 'roi': round(mean, 4),
            'roi_95ci': [round(mean - half, 4), round(mean + half, 4)],
            'closing_line_value': round(clv, 4) if clv is not None else None,
            'rule': f'1 birim, olasılık × oran − 1 > {min_edge:.0%}, oran ≤ {max_odds}',
            'note': 'ROI aralığı sıfırı kapsıyorsa sonuç şans eseri olabilir. Pozitif kapanış oranı farkı (CLV) en güvenilir işarettir.'}


def passes_gate(result, *, min_bets=60):
    """Recommendations are only switched on when history supports them."""
    vb = (result or {}).get('value_betting') or {}
    clv = vb.get('closing_line_value')
    return bool(vb.get('bets', 0) >= min_bets and vb.get('roi', -1) > 0 and clv is not None and clv > 0)
