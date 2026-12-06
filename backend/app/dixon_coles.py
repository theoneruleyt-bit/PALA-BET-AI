"""Dixon-Coles (1997) goal model with exponential time decay.

log(lambda_home) = mu + home_adv + attack[home] + defence[away]
log(lambda_away) = mu +            attack[away] + defence[home]

* every team gets its own attack and defence strength, estimated jointly, so
  goals against strong opponents count for more than goals against weak ones;
* recent matches weigh more (half-life ~ HALF_LIFE_DAYS);
* a ridge prior pulls teams with little data toward average (newly promoted
  teams toward a below-average prior);
* the rho term corrects the 0-0 / 1-0 / 0-1 / 1-1 frequencies that the plain
  independent-Poisson model gets wrong (it under-predicts draws).
Only matches strictly before the prediction date are ever used.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from datetime import datetime

import numpy as np
from scipy.optimize import minimize, minimize_scalar
from scipy.stats import poisson

HALF_LIFE_DAYS = 240
RIDGE = 2.0               # strength of the pull toward the prior
NEWCOMER_ATTACK = -0.20   # prior for teams without previous-season data
NEWCOMER_DEFENCE = 0.15
MAX_GOALS = 10


@dataclass
class DixonColes:
    teams: list[str]
    attack: np.ndarray
    defence: np.ndarray
    mu: float
    home_adv: float
    rho: float
    fitted_at: datetime
    n_matches: int
    weights_by_team: dict = field(default_factory=dict)

    # ---------------------------------------------------------- prediction
    def index(self, team: str) -> int | None:
        try:
            return self.teams.index(team)
        except ValueError:
            return None

    def rates(self, home: str, away: str) -> tuple[float, float]:
        i, j = self.index(home), self.index(away)
        ai, di = (self.attack[i], self.defence[i]) if i is not None else (NEWCOMER_ATTACK, NEWCOMER_DEFENCE)
        aj, dj = (self.attack[j], self.defence[j]) if j is not None else (NEWCOMER_ATTACK, NEWCOMER_DEFENCE)
        lh = math.exp(self.mu + self.home_adv + ai + dj)
        la = math.exp(self.mu + aj + di)
        return lh, la

    def score_matrix(self, home: str, away: str) -> np.ndarray:
        lh, la = self.rates(home, away)
        return score_matrix(lh, la, self.rho)

    def team_ratings(self):
        rows = []
        for k, t in enumerate(self.teams):
            rows.append({'team': t, 'attack': round(float(math.exp(self.attack[k])), 3),
                         'defence': round(float(math.exp(self.defence[k])), 3),
                         'weight': round(self.weights_by_team.get(t, 0.0), 1)})
        return sorted(rows, key=lambda r: r['defence'] / r['attack'])


def _tau(x, y, lh, la, rho):
    t = np.ones_like(lh)
    t = np.where((x == 0) & (y == 0), 1 - lh * la * rho, t)
    t = np.where((x == 0) & (y == 1), 1 + lh * rho, t)
    t = np.where((x == 1) & (y == 0), 1 + la * rho, t)
    t = np.where((x == 1) & (y == 1), 1 - rho, t)
    return t


def score_matrix(lh: float, la: float, rho: float = 0.0, max_goals: int = MAX_GOALS) -> np.ndarray:
    g = np.arange(max_goals + 1)
    m = np.outer(poisson.pmf(g, lh), poisson.pmf(g, la))
    m[0, 0] *= 1 - lh * la * rho
    m[0, 1] *= 1 + lh * rho
    m[1, 0] *= 1 + la * rho
    m[1, 1] *= 1 - rho
    m = np.clip(m, 0, None)
    return m / m.sum()


def fit(matches: list[dict], ref_date: datetime, *, half_life: float = HALF_LIFE_DAYS,
        ridge: float = RIDGE, max_age_days: int = 1500, shots_mix: float = 0.0) -> DixonColes:
    """shots_mix > 0 blends goals with a shots-on-target goal estimate
    (goals are noisy; shots on target are a steadier signal of team strength)."""
    train = [m for m in matches if m['date'] < ref_date and (ref_date - m['date']).days <= max_age_days]
    if len(train) < 30:
        raise ValueError('Not enough matches to fit')
    teams = sorted({m['home'] for m in train} | {m['away'] for m in train})
    idx = {t: k for k, t in enumerate(teams)}
    n = len(teams)
    hi = np.array([idx[m['home']] for m in train])
    ai = np.array([idx[m['away']] for m in train])
    hg = np.array([m['hg'] for m in train], dtype=float)
    ag = np.array([m['ag'] for m in train], dtype=float)
    age = np.array([(ref_date - m['date']).total_seconds() / 86400 for m in train])
    w = np.exp(-math.log(2) / half_life * age)

    # target "goals" for the strength fit (rho still uses the real scores)
    th, ta = hg.copy(), ag.copy()
    if shots_mix > 0:
        hst = np.array([(m.get('stats') or {}).get('HST', np.nan) for m in train], dtype=float)
        ast = np.array([(m.get('stats') or {}).get('AST', np.nan) for m in train], dtype=float)
        ok = ~np.isnan(hst) & ~np.isnan(ast)
        if ok.sum() >= 30 and (hst[ok] + ast[ok]).sum() > 0:
            conv = (hg[ok] + ag[ok]).sum() / (hst[ok] + ast[ok]).sum()
            th[ok] = (1 - shots_mix) * hg[ok] + shots_mix * conv * hst[ok]
            ta[ok] = (1 - shots_mix) * ag[ok] + shots_mix * conv * ast[ok]

    # priors: newly promoted teams (absent from earlier seasons) start below average
    last_season = max((m.get('season') or 0) for m in train)
    seen_before = {m[s] for m in train if (m.get('season') or 0) < last_season for s in ('home', 'away')}
    newcomer = np.array([last_season and seen_before and t not in seen_before for t in teams], dtype=bool)
    prior_a = np.where(newcomer, NEWCOMER_ATTACK, 0.0)
    prior_d = np.where(newcomer, NEWCOMER_DEFENCE, 0.0)

    base = math.log(max((th * w).sum() + (ta * w).sum(), 1e-6) / (2 * w.sum()))

    def unpack(p):
        return p[0], p[1], p[2:2 + n], p[2 + n:]

    def nll(p):
        mu, home, att, dfc = unpack(p)
        lh_log = mu + home + att[hi] + dfc[ai]
        la_log = mu + att[ai] + dfc[hi]
        lh, la = np.exp(lh_log), np.exp(la_log)
        val = (w * (lh - th * lh_log + la - ta * la_log)).sum()
        val += ridge * (((att - prior_a) ** 2).sum() + ((dfc - prior_d) ** 2).sum())
        rh, ra = w * (lh - th), w * (la - ta)
        g = np.empty_like(p)
        g[0] = rh.sum() + ra.sum()
        g[1] = rh.sum()
        g_att = np.bincount(hi, rh, n) + np.bincount(ai, ra, n) + 2 * ridge * (att - prior_a)
        g_def = np.bincount(ai, rh, n) + np.bincount(hi, ra, n) + 2 * ridge * (dfc - prior_d)
        g[2:2 + n], g[2 + n:] = g_att, g_def
        return val, g

    p0 = np.concatenate([[base, 0.25], prior_a, prior_d])
    res = minimize(nll, p0, jac=True, method='L-BFGS-B')
    mu, home, att, dfc = unpack(res.x)
    # identifiability: centre attack/defence, fold the shift into mu
    shift = att.mean() + dfc.mean()
    att, dfc, mu = att - att.mean(), dfc - dfc.mean(), mu + shift

    lh = np.exp(mu + home + att[hi] + dfc[ai])
    la = np.exp(mu + att[ai] + dfc[hi])

    def rho_nll(r):
        t = _tau(hg, ag, lh, la, r)
        if np.any(t <= 0):
            return 1e12
        return -(w * np.log(t)).sum()

    rho = minimize_scalar(rho_nll, bounds=(-0.2, 0.2), method='bounded').x
    weights_by_team = {t: float(w[hi == k].sum() + w[ai == k].sum()) for t, k in idx.items()}
    return DixonColes(teams, att, dfc, float(mu), float(home), float(rho), ref_date, len(train), weights_by_team)


# ------------------------------------------------------------- markets

def markets_from_matrix(m: np.ndarray) -> dict:
    n = m.shape[0]
    i, j = np.indices(m.shape)
    tot = i + j

    def p(mask):
        return round(float(m[mask].sum()), 5)

    top = sorted(((a, b, m[a, b]) for a in range(min(n, 8)) for b in range(min(n, 8))), key=lambda x: -x[2])[:5]
    return {
        '1x2': {'home': p(i > j), 'draw': p(i == j), 'away': p(i < j)},
        'goal_lines': {str(k / 2): {'over': p(tot > k / 2), 'under': p(tot < k / 2)} for k in (1, 3, 5, 7, 9)},
        'btts': {'yes': p((i > 0) & (j > 0)), 'no': p((i == 0) | (j == 0))},
        'team_goals': {'home_over_0_5': p(i >= 1), 'away_over_0_5': p(j >= 1),
                       'home_over_1_5': p(i >= 2), 'away_over_1_5': p(j >= 2)},
        'double_chance': {'1X': p(i >= j), 'X2': p(i <= j), '12': p(i != j)},
        'correct_score_top5': [{'score': f'{a}-{b}', 'probability': round(float(q), 5)} for a, b, q in top],
    }
