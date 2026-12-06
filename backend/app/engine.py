"""Glue between data, model and value assessment, with caching."""
from __future__ import annotations

import math
import time
from datetime import datetime, timedelta, timezone
from threading import Lock, Thread

from . import dixon_coles as dc
from . import backtest
from .history import LEAGUES, HistoryError, load_fd_upcoming, load_history, resolve_team, canonical
from .value import assess, implied_probabilities, pool

_MODEL_TTL = 3600
_BT_TTL = 12 * 3600
_models: dict = {}
_backtests: dict = {}
_lock = Lock()
_validating: set = set()

# Production settings. Chosen by walk-forward backtests against real odds
# (see /v3/backtest/{league}?blend=..&shots_mix=..). blend = model weight
# when pooling with the market's implied probabilities.
CONFIG = {'blend': 0.3, 'shots_mix': 0.5}

METHOD = 'Dixon-Coles (takım hücum/savunma gücü, rakip gücü, ev avantajı, zaman ağırlığı, beraberlik düzeltmesi)'
DISCLAIMER = 'Olasılık tahminidir, garanti değildir. Bahis oranları da güçlü modellere dayanır; uzun vadede kazanmak zordur.'


def get_model(league: str, *, now: datetime | None = None):
    """Return (model, matches, source). Refit at most hourly."""
    with _lock:
        item = _models.get(league)
        if item and time.monotonic() - item[0] < _MODEL_TTL and now is None:
            return item[1]
    matches, source = load_history(league)
    ref = now or datetime.now(timezone.utc)
    model = dc.fit(matches, ref, shots_mix=CONFIG['shots_mix'])
    value = (model, matches, source)
    if now is None:
        with _lock:
            _models[league] = (time.monotonic(), value)
    return value


def _team_form(matches, team, before, n=5):
    games = [m for m in matches if (m['home'] == team or m['away'] == team) and m['date'] < before][-n:]
    form = []
    for m in games:
        gf, ga = (m['hg'], m['ag']) if m['home'] == team else (m['ag'], m['hg'])
        form.append('G' if gf > ga else ('B' if gf == ga else 'M'))
    return ''.join(form)


def _h2h(matches, home, away, before, n=6):
    if not home or not away:
        return []
    games = [m for m in matches if {m['home'], m['away']} == {home, away} and m['date'] < before][-n:]
    return [{'date': m['date'].date().isoformat(), 'home': m['home'], 'away': m['away'],
             'hg': m['hg'], 'ag': m['ag']} for m in reversed(games)]


def predict_match(league: str, home: str, away: str, *, kickoff: datetime | None = None, odds: dict | None = None):
    model, matches, source = get_model(league)
    known = model.teams
    h, a = resolve_team(home, known), resolve_team(away, known)
    lh, la = model.rates(h or home, a or away)
    mx = dc.score_matrix(lh, la, model.rho)
    mk = dc.markets_from_matrix(mx)
    probs = mk['1x2']
    if odds is None:
        odds = find_odds(league, h or home, a or away, kickoff)
    decision = probs
    if odds:
        b = pool((probs['home'], probs['draw'], probs['away']), implied_probabilities(odds), CONFIG['blend'])
        decision = {'home': b[0], 'draw': b[1], 'away': b[2]}
    gate_ok, gate_reason = recommendation_gate(league)
    before = kickoff or datetime.now(timezone.utc)
    w = model.weights_by_team
    confidence = 'yüksek' if h and a and min(w.get(h, 0), w.get(a, 0)) >= 25 else ('orta' if h and a else 'düşük')
    return {
        'home': home, 'away': away, 'matched_teams': {'home': h, 'away': a},
        'expected_goals': {'home': round(lh, 3), 'away': round(la, 3)},
        'probabilities': {**probs, 'over25': mk['goal_lines']['2.5']['over'],
                          'under25': mk['goal_lines']['2.5']['under'], 'btts': mk['btts']['yes']},
        'markets': mk,
        'form': {'home': _team_form(matches, h, before) if h else '', 'away': _team_form(matches, a, before) if a else ''},
        'h2h': _h2h(matches, h, a, before),
        'value': assess(decision, odds, enabled=gate_ok, gate_reason=gate_reason),
        'confidence': confidence,
        'model': {'method': METHOD, 'fitted_at': model.fitted_at.isoformat(), 'training_matches': model.n_matches,
                  'home_advantage': round(math.exp(model.home_adv), 3),
                  'rho': round(model.rho, 4), 'data_source': source},
        'disclaimer': DISCLAIMER,
    }


def find_odds(league, home, away, kickoff=None):
    cfg = LEAGUES.get(league, {})
    if 'fd' not in cfg:
        return None
    try:
        upcoming = load_fd_upcoming(cfg['fd'])
    except Exception:
        return None
    for m in upcoming:
        if canonical(m['home']) == canonical(home) and canonical(m['away']) == canonical(away):
            if kickoff is None or abs((m['date'] - kickoff).days) <= 3:
                return m.get('odds')
    names = sorted({x['home'] for x in upcoming} | {x['away'] for x in upcoming})
    rh, ra = resolve_team(home, names), resolve_team(away, names)
    for m in upcoming:
        if rh and ra and m['home'] == rh and m['away'] == ra:
            return m.get('odds')
    return None


def upcoming(league: str, days: int = 10):
    """Predictions for upcoming fixtures, with odds and value flags when available.

    Fixture list (and display names) come from the fixture feed when it exists;
    football-data's fixtures.csv only lists the next few days but carries odds,
    so odds are attached by team-name matching.
    """
    cfg = LEAGUES.get(league)
    if cfg is None:
        raise HistoryError('Unknown league')
    now = datetime.now(timezone.utc)
    lo, hi = now - timedelta(hours=3), now + timedelta(days=days)
    fd = []
    if 'fd' in cfg:
        try:
            fd = [m for m in load_fd_upcoming(cfg['fd']) if lo <= m['date'] <= hi]
        except Exception:
            fd = []
    feed = [f for f in _fallback_fixtures(league) if lo <= f[2] <= hi]
    fixtures = []
    if feed:
        fd_names = sorted({x['home'] for x in fd} | {x['away'] for x in fd})
        for h, a, d in feed:
            rh, ra = resolve_team(h, fd_names), resolve_team(a, fd_names)
            odds = next((x.get('odds') for x in fd if rh and ra and x['home'] == rh and x['away'] == ra
                         and abs((x['date'] - d).total_seconds()) < 3 * 86400), None)
            fixtures.append((h, a, d, odds))
    else:
        fixtures = [(m['home'], m['away'], m['date'], m.get('odds')) for m in fd]
    out = []
    for h, a, d, odds in sorted(fixtures, key=lambda f: f[2]):
        p = predict_match(league, h, a, kickoff=d, odds=odds if odds else {})
        out.append({'utc_date': d.isoformat(), **{k: p[k] for k in ('home', 'away', 'expected_goals', 'probabilities', 'form', 'value', 'confidence')}})
    picks = [x for x in out if x['value'].get('recommendation')]
    return {'league': league, 'name': cfg['name'], 'matches': out, 'value_picks': len(picks),
            'odds_available': any(x['value'].get('status') == 'ok' for x in out), 'disclaimer': DISCLAIMER}


def _fallback_fixtures(league):
    from .turkey import fixtures as tr_fixtures
    from .openligadb import get_matches, LEAGUES as OLG
    try:
        if league == 'TR1':
            data = tr_fixtures()
        elif league in OLG:
            data = get_matches(league)
        else:
            return []
    except Exception:
        return []
    res = []
    for m in data['matches']:
        if m.get('status') == 'SCHEDULED':
            try:
                res.append((m['home'], m['away'], datetime.fromisoformat(m['utc_date'].replace('Z', '+00:00'))))
            except (ValueError, KeyError):
                continue
    return res


def league_backtest(league: str, seasons: int = 2, *, blend: float | None = None,
                    shots_mix: float | None = None, min_edge: float = 0.05):
    blend = CONFIG['blend'] if blend is None else blend
    shots_mix = CONFIG['shots_mix'] if shots_mix is None else shots_mix
    key = (league, seasons, round(blend, 3), round(shots_mix, 3), round(min_edge, 3))
    with _lock:
        item = _backtests.get(key)
        if item and time.monotonic() - item[0] < _BT_TTL:
            return item[1]
    matches, source = load_history(league, n_seasons=seasons + 2)
    first = max(m['season'] for m in matches) - seasons + 1
    start = min(m['date'] for m in matches if m['season'] == first)
    result = {'league': league, 'data_source': source,
              **backtest.run(matches, test_from=start, blend=blend, shots_mix=shots_mix, min_edge=min_edge)}
    result['recommendations_enabled'] = backtest.passes_gate(result)
    with _lock:
        _backtests[key] = (time.monotonic(), result)
    return result


def _production_key(league):
    return (league, 2, round(CONFIG['blend'], 3), round(CONFIG['shots_mix'], 3), 0.05)


def recommendation_gate(league: str):
    """(enabled, reason). Recommendations stay off until the league's
    walk-forward backtest with production settings shows positive ROI and CLV.
    The backtest is started in the background on first use."""
    with _lock:
        item = _backtests.get(_production_key(league))
        result = item[1] if item and time.monotonic() - item[0] < _BT_TTL else None
        start = result is None and league not in _validating
        if start:
            _validating.add(league)
    if start:
        def work():
            try:
                league_backtest(league)
            except Exception:
                pass
            finally:
                with _lock:
                    _validating.discard(league)
        Thread(target=work, daemon=True).start()
    if result is None:
        return False, 'Model bu ligde geçmiş verilerle doğrulanıyor; doğrulama bitene kadar öneri verilmiyor.'
    if backtest.passes_gate(result):
        return True, ''
    vb = result.get('value_betting')
    if not vb or not vb.get('bets'):
        return False, 'Geçmiş oran verisi olmadığı için model piyasaya karşı doğrulanamadı; öneri verilmiyor.'
    return False, (f"Bu ligde model geçmiş testte piyasayı yenemedi (getiri {vb.get('roi', 0):+.1%}). "
                   'Öneri verilmiyor; tablo yalnızca bilgi amaçlıdır.')


def research_payload(league: str, home: str, away: str, kickoff: datetime | None):
    """Response in the shape the Android app already reads (/research)."""
    p = predict_match(league, home, away, kickoff=kickoff)
    mk = p['markets']
    sample_h = round(get_model(league)[0].weights_by_team.get(p['matched_teams']['home'] or '', 0))
    sample_a = round(get_model(league)[0].weights_by_team.get(p['matched_teams']['away'] or '', 0))
    analysis = {'probabilities': p['probabilities'], 'goal_rates': p['expected_goals'],
                'sample': {'home': sample_h, 'away': sample_a}, 'method': METHOD,
                'disclaimer': DISCLAIMER, 'form': p['form'], 'confidence': p['confidence'], 'h2h': p['h2h']}
    markets = {k: mk[k] for k in ('goal_lines', 'team_goals', 'double_chance', 'correct_score_top5', 'btts')}
    markets.update({'first_half': 'unavailable', 'corners': 'unavailable', 'cards': 'unavailable'})
    return analysis, markets, p
