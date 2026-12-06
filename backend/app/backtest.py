"""Honest walk-forward evaluation.

For every match in the test window the model is refitted using ONLY matches
played before it (refit at most every `refit_days`). We then compare:
  * model vs. a naive baseline (league home/draw/away frequencies so far)
  * model vs. the bookmakers' own implied probabilities (when odds exist)
  * a flat-stake value-bet simulation: bet 1 unit when model_prob * odds - 1
    exceeds `min_edge`. Settled at the pre-match odds; closing odds reported too.
"""
from __future__ import annotations

import math
from datetime import timedelta

from . import dixon_coles as dc
from .value import implied_probabilities


def _outcome(m):
    return 0 if m['hg'] > m['ag'] else (1 if m['hg'] == m['ag'] else 2)


def _logloss(p, o):
    return -math.log(max(p[o], 1e-12))


def _brier(p, o):
    return sum((p[k] - (k == o)) ** 2 for k in range(3))


def run(matches, *, test_from, refit_days=7, min_edge=0.05, max_odds=6.0, min_train=150,
        half_life=dc.HALF_LIFE_DAYS, markets=('1x2',)):
    matches = sorted(matches, key=lambda m: m['date'])
    test = [m for m in matches if m['date'] >= test_from]
    model, fitted_on = None, None
    rows = []
    for m in test:
        if model is None or (m['date'] - fitted_on) >= timedelta(days=refit_days):
            prior = [x for x in matches if x['date'] < m['date']]
            if len(prior) < min_train:
                continue
            model, fitted_on = dc.fit(prior, m['date'], half_life=half_life), m['date']
            hist = [_outcome(x) for x in prior[-760:]]
            base = [hist.count(k) / len(hist) for k in range(3)]
        mx = model.score_matrix(m['home'], m['away'])
        mk = dc.markets_from_matrix(mx)
        p = (mk['1x2']['home'], mk['1x2']['draw'], mk['1x2']['away'])
        rows.append({'m': m, 'p': p, 'base': tuple(base), 'over25': mk['goal_lines']['2.5']['over']})
    return summarise(rows, min_edge=min_edge, max_odds=max_odds)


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


def summarise(rows, *, min_edge=0.05, max_odds=6.0):
    if not rows:
        return {'evaluated_matches': 0}
    n = len(rows)
    out = {'evaluated_matches': n,
           'period': {'from': rows[0]['m']['date'].date().isoformat(), 'to': rows[-1]['m']['date'].date().isoformat()}}

    def metrics(key):
        ll = sum(_logloss(r[key], _outcome(r['m'])) for r in rows) / n
        br = sum(_brier(r[key], _outcome(r['m'])) for r in rows) / n
        acc = sum(max(range(3), key=lambda k: r[key][k]) == _outcome(r['m']) for r in rows) / n
        return {'log_loss': round(ll, 4), 'brier': round(br, 4), 'accuracy': round(acc, 4)}

    out['model'] = metrics('p')
    out['baseline_frequencies'] = metrics('base')
    with_odds = [r for r in rows if r['m'].get('odds')]
    if with_odds:
        for r in with_odds:
            r['mkt'] = implied_probabilities(r['m']['odds'])
        sub = summarise_subset(with_odds)
        out['market_comparison'] = sub
    out['calibration'] = _calibration(rows)

    # over/under 2.5 accuracy
    ou = [r for r in rows]
    out['over25'] = {'accuracy': round(sum((r['over25'] > .5) == (r['m']['hg'] + r['m']['ag'] > 2.5) for r in ou) / n, 4),
                     'log_loss': round(sum(-math.log(max(r['over25'] if r['m']['hg'] + r['m']['ag'] > 2.5 else 1 - r['over25'], 1e-12)) for r in ou) / n, 4)}
    if with_odds:
        out['value_betting'] = simulate_bets(with_odds, min_edge=min_edge, max_odds=max_odds)
    return out


def summarise_subset(rows):
    n = len(rows)
    res = {}
    for key, name in (('p', 'model'), ('mkt', 'market')):
        ll = sum(_logloss(r[key], _outcome(r['m'])) for r in rows) / n
        acc = sum(max(range(3), key=lambda k: r[key][k]) == _outcome(r['m']) for r in rows) / n
        res[name] = {'log_loss': round(ll, 4), 'accuracy': round(acc, 4)}
    res['matches_with_odds'] = n
    res['note'] = 'Lower log-loss is better. Beating the market here is rare and meaningful.'
    return res


def simulate_bets(rows, *, min_edge=0.05, max_odds=6.0):
    keys = ('H', 'D', 'A')
    bets = []
    for r in rows:
        odds = r['m']['odds']
        best = None
        for k in range(3):
            o = odds[keys[k]]
            ev = r['p'][k] * o - 1
            if ev > min_edge and o <= max_odds and (best is None or ev > best[1]):
                best = (k, ev, o)
        if best:
            k, ev, o = best
            won = _outcome(r['m']) == k
            close = (r['m'].get('odds_close') or {}).get(keys[k])
            bets.append({'won': won, 'odds': o, 'ev': ev, 'close': close})
    if not bets:
        return {'bets': 0}
    profit = sum((b['odds'] - 1) if b['won'] else -1 for b in bets)
    with_close = [b for b in bets if b['close']]
    clv = (sum(b['odds'] / b['close'] - 1 for b in with_close) / len(with_close)) if with_close else None
    # rough 95% interval for ROI (flat stakes)
    mean = profit / len(bets)
    var = sum((((b['odds'] - 1) if b['won'] else -1) - mean) ** 2 for b in bets) / max(len(bets) - 1, 1)
    half = 1.96 * math.sqrt(var / len(bets))
    return {'bets': len(bets), 'win_rate': round(sum(b['won'] for b in bets) / len(bets), 4),
            'avg_odds': round(sum(b['odds'] for b in bets) / len(bets), 3),
            'profit_units': round(profit, 2), 'roi': round(mean, 4),
            'roi_95ci': [round(mean - half, 4), round(mean + half, 4)],
            'closing_line_value': round(clv, 4) if clv is not None else None,
            'rule': f'1 birim, model olasılığı × oran − 1 > {min_edge:.0%}, oran ≤ {max_odds}',
            'note': 'ROI aralığı sıfırı kapsıyorsa sonuç şans eseri olabilir. Pozitif kapanış oranı farkı (CLV) en güvenilir işarettir.'}
