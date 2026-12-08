"""statistical_compute (blueprint Ch.12.9, Ch.16.2): fixed, parameterised statistical functions.

The model chooses a function, names columns of the run's data file or passes numbers, and never writes code. Every
number an analysis reports must come from here (the Statistical Analysis Agent checks its output against these
results). Functions run on SciPy and statsmodels (D87); results are rounded to 6 significant digits.

Column conventions: ``[value, group]`` for group comparisons, ``[x, y]`` for paired data and correlations,
``[outcome, predictor, ...]`` for regressions. Two-sample functions also accept ``parameters.a`` and ``parameters.b``
(lists of numbers) when there is no data file.
"""
import io
import math
from typing import Any

import numpy as np
import pandas as pd
from scipy import stats

from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.schemas.data import DataFile  # noqa: F401  (re-exported: the data tools and evals use stats.DataFile)

#: The Core's missing-value markers (CsvProfile), compared case-insensitively.
MISSING = {"", "na", "n/a", "nan", "null", "none", "-"}
TRUE, FALSE = {"true", "yes"}, {"false", "no"}
ALTERNATIVES = {"two-sided", "less", "greater"}
CORRECTIONS = {"bonferroni", "holm", "fdr_bh"}
SMALL_GROUP = 30


class StatError(AgentError):
    """A call the model can correct (unknown column, wrong parameter); the message goes back to it."""

    def __init__(self, message: str):
        super().__init__(ErrorClass.INPUT, "STAT_INPUT", message)


def frame(f: DataFile) -> pd.DataFrame:
    """Typed columns: numbers for INTEGER and NUMBER, booleans as 0/1, text as strings; missing markers as NaN."""
    df = pd.read_csv(io.StringIO(f.text), sep=f.delimiter, dtype=str, keep_default_na=False, skipinitialspace=False)
    df.columns = [c.strip() for c in df.columns]
    types = f.types()
    out = {}
    for name in df.columns:
        raw = df[name].str.strip()
        raw = raw.where(~raw.str.lower().isin(MISSING))
        kind = types.get(name, "TEXT")
        if kind in ("INTEGER", "NUMBER"):
            out[name] = pd.to_numeric(raw, errors="coerce")
        elif kind == "BOOLEAN":
            low = raw.str.lower()
            out[name] = low.map(lambda v: 1 if v in TRUE else 0 if v in FALSE else pd.NA).astype("Int64")
        else:
            out[name] = raw
    return pd.DataFrame(out)


# ---- helpers ----------------------------------------------------------------------------------------------------

def num(x: Any) -> float | int | None:
    """JSON-safe, rounded to 6 significant digits; NaN and infinities become null."""
    if x is None:
        return None
    if isinstance(x, (bool, np.bool_)):
        return int(bool(x))
    if isinstance(x, (int, np.integer)):
        return int(x)
    x = float(x)
    if not math.isfinite(x):
        return None
    return 0.0 if x == 0 else float(f"{x:.6g}")


def _cols(df: pd.DataFrame | None, columns: list[str], n: int, what: str) -> list[str]:
    if df is None:
        raise StatError("this function needs data_file_id and columns, or numbers in parameters")
    if len(columns) < n:
        raise StatError(f"give {n} column(s): {what}")
    unknown = [c for c in columns if c not in df.columns]
    if unknown:
        raise StatError(f"unknown column(s) {unknown}; the file has {list(df.columns)}")
    return columns


def _numeric(df: pd.DataFrame, column: str) -> pd.Series:
    s = df[column]
    if not pd.api.types.is_numeric_dtype(s):
        raise StatError(f"column {column!r} is not numeric")
    return s


def _alt(p: dict) -> str:
    alt = str(p.get("alternative", "two-sided"))
    if alt not in ALTERNATIVES:
        raise StatError(f"alternative must be one of {sorted(ALTERNATIVES)}")
    return alt


def _float(p: dict, key: str, default: float | None = None, lo: float | None = None, hi: float | None = None
           ) -> float:
    v = p.get(key, default)
    if v is None or isinstance(v, (bool, list, str)):
        raise StatError(f"parameter {key!r} must be a number")
    v = float(v)
    if (lo is not None and v <= lo) or (hi is not None and v >= hi):
        raise StatError(f"parameter {key!r} must be between {lo} and {hi}")
    return v


def _list(p: dict, key: str) -> list[float] | None:
    v = p.get(key)
    if v is None:
        return None
    if not isinstance(v, list) or not all(isinstance(x, (int, float)) for x in v):
        raise StatError(f"parameter {key!r} must be a list of numbers")
    return [float(x) for x in v]


def _two_groups(df, columns, p, warnings) -> tuple[np.ndarray, np.ndarray, list[str]]:
    """Two samples, from parameters a/b or from [value, group] with exactly two groups."""
    a, b = _list(p, "a"), _list(p, "b")
    if a is not None and b is not None:
        if len(a) < 2 or len(b) < 2:
            raise StatError("a and b need at least 2 values each")
        return np.array(a), np.array(b), ["a", "b"]
    value, group = _cols(df, columns, 2, "[value, group]")[:2]
    groups = _groups(df, value, group, warnings)
    if len(groups) != 2:
        raise StatError(f"column {group!r} has {len(groups)} groups; this test compares exactly 2")
    (ga, xa), (gb, xb) = groups.items()
    return xa, xb, [ga, gb]


def _groups(df, value, group, warnings) -> dict[str, np.ndarray]:
    y = _numeric(df, value)
    keep = y.notna() & df[group].notna()
    dropped = int((~keep).sum())
    if dropped:
        warnings.append(f"{dropped} row(s) with a missing {value!r} or {group!r} were left out")
    out = {str(k): v[value].to_numpy(dtype=float) for k, v in df[keep].groupby(group, sort=True)}
    if any(len(v) < 2 for v in out.values()):
        raise StatError("every group needs at least 2 values")
    if any(len(v) < SMALL_GROUP for v in out.values()):
        warnings.append(f"at least one group has fewer than {SMALL_GROUP} values")
    return out


def _paired(df, columns, p, warnings) -> tuple[np.ndarray, np.ndarray]:
    a, b = _list(p, "a"), _list(p, "b")
    if a is not None and b is not None:
        if len(a) != len(b):
            raise StatError("paired samples a and b must have the same length")
        return np.array(a), np.array(b)
    x, y = _cols(df, columns, 2, "[x, y]")[:2]
    sx, sy = _numeric(df, x), _numeric(df, y)
    keep = sx.notna() & sy.notna()
    if int((~keep).sum()):
        warnings.append(f"{int((~keep).sum())} row(s) with a missing value were left out")
    if int(keep.sum()) < 3:
        raise StatError("at least 3 complete pairs are needed")
    return sx[keep].to_numpy(dtype=float), sy[keep].to_numpy(dtype=float)


def _summary(name: str, x: np.ndarray) -> dict:
    return {"group": name, "n": len(x), "mean": num(np.mean(x)), "sd": num(np.std(x, ddof=1)) if len(x) > 1 else None,
            "median": num(np.median(x))}


# ---- functions --------------------------------------------------------------------------------------------------

def descriptive(df, columns, p, warnings) -> dict:
    cols = _cols(df, columns, 1, "one or more columns")
    group = p.get("group")
    if group is not None and group not in df.columns:
        raise StatError(f"unknown group column {group!r}")
    out = []
    for c in cols:
        s = df[c]
        if pd.api.types.is_numeric_dtype(s):
            parts = [(None, s)] if group is None else [(str(k), g[c]) for k, g in df.groupby(group, sort=True)]
            for label, v in parts:
                x = v.dropna().to_numpy(dtype=float)
                row = {"column": c, "n": len(x), "missing": int(v.isna().sum())}
                if label is not None:
                    row["group"] = label
                if len(x):
                    q1, med, q3 = np.percentile(x, [25, 50, 75])
                    row |= {"mean": num(x.mean()), "sd": num(x.std(ddof=1)) if len(x) > 1 else None,
                            "median": num(med), "q1": num(q1), "q3": num(q3), "min": num(x.min()),
                            "max": num(x.max())}
                out.append(row)
        else:
            counts = s.dropna().value_counts()
            out.append({"column": c, "n": int(s.notna().sum()), "missing": int(s.isna().sum()),
                        "levels": {str(k): int(v) for k, v in counts.head(20).items()},
                        "distinct": int(counts.size)})
    return {"variables": out}


def shapiro_wilk(df, columns, p, warnings) -> dict:
    (c,) = _cols(df, columns, 1, "[value]")[:1]
    group = p.get("group")
    parts = ([("all", _numeric(df, c).dropna())] if group is None
             else [(str(k), _numeric(g, c).dropna()) for k, g in df.groupby(group, sort=True)])
    out = []
    for label, s in parts:
        x = s.to_numpy(dtype=float)
        if not 3 <= len(x) <= 5000:
            raise StatError("Shapiro-Wilk needs 3 to 5000 values per group")
        r = stats.shapiro(x)
        out.append({"group": label, "n": len(x), "statistic": num(r.statistic), "p_value": num(r.pvalue)})
    return {"tests": out}


def levene(df, columns, p, warnings) -> dict:
    value, group = _cols(df, columns, 2, "[value, group]")[:2]
    groups = _groups(df, value, group, warnings)
    r = stats.levene(*groups.values(), center="median")
    return {"statistic": num(r.statistic), "p_value": num(r.pvalue), "groups": len(groups)}


def _t(df, columns, p, warnings, equal_var: bool) -> dict:
    a, b, names = _two_groups(df, columns, p, warnings)
    r = stats.ttest_ind(a, b, equal_var=equal_var, alternative=_alt(p))
    ci = r.confidence_interval(0.95)
    pooled = math.sqrt(((len(a) - 1) * a.var(ddof=1) + (len(b) - 1) * b.var(ddof=1)) / (len(a) + len(b) - 2))
    return {"statistic": num(r.statistic), "df": num(r.df), "p_value": num(r.pvalue),
            "mean_difference": num(a.mean() - b.mean()), "ci95_low": num(ci.low), "ci95_high": num(ci.high),
            "cohens_d": num((a.mean() - b.mean()) / pooled) if pooled else None,
            "groups": [_summary(names[0], a), _summary(names[1], b)]}


def t_test_independent(df, columns, p, warnings) -> dict:
    return _t(df, columns, p, warnings, equal_var=True)


def welch_t_test(df, columns, p, warnings) -> dict:
    return _t(df, columns, p, warnings, equal_var=False)


def t_test_paired(df, columns, p, warnings) -> dict:
    x, y = _paired(df, columns, p, warnings)
    r = stats.ttest_rel(x, y, alternative=_alt(p))
    ci = r.confidence_interval(0.95)
    d = x - y
    return {"statistic": num(r.statistic), "df": num(r.df), "p_value": num(r.pvalue), "n": len(d),
            "mean_difference": num(d.mean()), "ci95_low": num(ci.low), "ci95_high": num(ci.high),
            "cohens_dz": num(d.mean() / d.std(ddof=1)) if d.std(ddof=1) else None}


def mann_whitney_u(df, columns, p, warnings) -> dict:
    a, b, names = _two_groups(df, columns, p, warnings)
    r = stats.mannwhitneyu(a, b, alternative=_alt(p))
    return {"statistic": num(r.statistic), "p_value": num(r.pvalue),
            "rank_biserial": num(1 - 2 * r.statistic / (len(a) * len(b))),
            "groups": [_summary(names[0], a), _summary(names[1], b)]}


def wilcoxon_signed_rank(df, columns, p, warnings) -> dict:
    x, y = _paired(df, columns, p, warnings)
    r = stats.wilcoxon(x, y, alternative=_alt(p))
    return {"statistic": num(r.statistic), "p_value": num(r.pvalue), "n": len(x),
            "median_difference": num(np.median(x - y))}


def one_way_anova(df, columns, p, warnings) -> dict:
    value, group = _cols(df, columns, 2, "[value, group]")[:2]
    groups = _groups(df, value, group, warnings)
    if len(groups) < 2:
        raise StatError("ANOVA needs at least 2 groups")
    r = stats.f_oneway(*groups.values())
    allx = np.concatenate(list(groups.values()))
    ss_between = sum(len(v) * (v.mean() - allx.mean()) ** 2 for v in groups.values())
    ss_total = ((allx - allx.mean()) ** 2).sum()
    return {"statistic": num(r.statistic), "df_between": len(groups) - 1, "df_within": len(allx) - len(groups),
            "p_value": num(r.pvalue), "eta_squared": num(ss_between / ss_total) if ss_total else None,
            "groups": [_summary(k, v) for k, v in groups.items()]}


def kruskal_wallis(df, columns, p, warnings) -> dict:
    value, group = _cols(df, columns, 2, "[value, group]")[:2]
    groups = _groups(df, value, group, warnings)
    if len(groups) < 2:
        raise StatError("Kruskal-Wallis needs at least 2 groups")
    r = stats.kruskal(*groups.values())
    n = sum(len(v) for v in groups.values())
    return {"statistic": num(r.statistic), "df": len(groups) - 1, "p_value": num(r.pvalue),
            "epsilon_squared": num(r.statistic / (n - 1)) if n > 1 else None,
            "groups": [_summary(k, v) for k, v in groups.items()]}


def _table(df, columns, warnings) -> pd.DataFrame:
    a, b = _cols(df, columns, 2, "[row variable, column variable]")[:2]
    keep = df[a].notna() & df[b].notna()
    if int((~keep).sum()):
        warnings.append(f"{int((~keep).sum())} row(s) with a missing value were left out")
    table = pd.crosstab(df.loc[keep, a], df.loc[keep, b])
    if table.shape[0] < 2 or table.shape[1] < 2:
        raise StatError("both variables need at least 2 levels")
    return table


def chi_square_independence(df, columns, p, warnings) -> dict:
    table = _table(df, columns, warnings)
    r = stats.chi2_contingency(table.to_numpy(), correction=bool(p.get("yates", True)))
    n = int(table.to_numpy().sum())
    if (r.expected_freq < 5).any():
        warnings.append("some expected counts are below 5; consider fisher_exact for a 2x2 table")
    k = min(table.shape) - 1
    return {"statistic": num(r.statistic), "df": int(r.dof), "p_value": num(r.pvalue), "n": n,
            "cramers_v": num(math.sqrt(r.statistic / (n * k))) if n and k else None,
            "min_expected": num(r.expected_freq.min()),
            "table": {str(i): {str(c): int(v) for c, v in row.items()} for i, row in table.iterrows()}}


def fisher_exact(df, columns, p, warnings) -> dict:
    table = _table(df, columns, warnings)
    if table.shape != (2, 2):
        raise StatError("Fisher's exact test needs a 2x2 table")
    r = stats.fisher_exact(table.to_numpy(), alternative=_alt(p))
    return {"odds_ratio": num(r.statistic), "p_value": num(r.pvalue), "n": int(table.to_numpy().sum()),
            "table": {str(i): {str(c): int(v) for c, v in row.items()} for i, row in table.iterrows()}}


def _correlation(df, columns, p, warnings, method: str) -> dict:
    x, y = _paired(df, columns, p, warnings)
    if method == "pearson":
        r = stats.pearsonr(x, y, alternative=_alt(p))
        ci = r.confidence_interval(0.95)
        return {"r": num(r.statistic), "p_value": num(r.pvalue), "n": len(x), "ci95_low": num(ci.low),
                "ci95_high": num(ci.high)}
    r = stats.spearmanr(x, y, alternative=_alt(p))
    return {"rho": num(r.statistic), "p_value": num(r.pvalue), "n": len(x)}


def pearson_correlation(df, columns, p, warnings) -> dict:
    return _correlation(df, columns, p, warnings, "pearson")


def spearman_correlation(df, columns, p, warnings) -> dict:
    return _correlation(df, columns, p, warnings, "spearman")


def _design(df, columns, warnings) -> tuple[pd.Series, pd.DataFrame]:
    cols = _cols(df, columns, 2, "[outcome, predictor, ...]")
    outcome, predictors = cols[0], cols[1:]
    data = df[cols].dropna()
    if len(data) < len(df):
        warnings.append(f"{len(df) - len(data)} row(s) with a missing value were left out")
    x = pd.get_dummies(data[predictors], drop_first=True, dtype=float).astype(float)
    if x.shape[1] == 0:
        raise StatError("the predictors have no variation")
    if len(data) <= x.shape[1] + 1:
        raise StatError("too few complete rows for this many predictors")
    import statsmodels.api as sm
    return data[outcome], sm.add_constant(x, has_constant="add")


def _coefficients(fit, odds: bool = False) -> list[dict]:
    ci = fit.conf_int(0.05)
    out = []
    for term in fit.params.index:
        row = {"term": str(term), "estimate": num(fit.params[term]), "std_error": num(fit.bse[term]),
               "statistic": num(fit.tvalues[term]), "p_value": num(fit.pvalues[term]),
               "ci95_low": num(ci.loc[term, 0]), "ci95_high": num(ci.loc[term, 1])}
        if odds:
            row["odds_ratio"] = num(math.exp(fit.params[term])) if abs(fit.params[term]) < 700 else None
        out.append(row)
    return out


def linear_regression(df, columns, p, warnings) -> dict:
    import statsmodels.api as sm
    y, x = _design(df, columns, warnings)
    if not pd.api.types.is_numeric_dtype(y):
        raise StatError(f"outcome {columns[0]!r} must be numeric for linear regression")
    fit = sm.OLS(y.astype(float), x).fit()
    return {"n": int(fit.nobs), "r_squared": num(fit.rsquared), "adj_r_squared": num(fit.rsquared_adj),
            "f_statistic": num(fit.fvalue), "f_p_value": num(fit.f_pvalue), "df_model": num(fit.df_model),
            "df_residual": num(fit.df_resid), "coefficients": _coefficients(fit)}


def logistic_regression(df, columns, p, warnings) -> dict:
    import statsmodels.api as sm
    y, x = _design(df, columns, warnings)
    levels = sorted(y.unique().tolist(), key=str)
    if len(levels) != 2:
        raise StatError(f"outcome {columns[0]!r} must have exactly 2 values; it has {len(levels)}")
    positive = p.get("positive", levels[1])
    if str(positive) not in {str(v) for v in levels}:
        raise StatError(f"positive must be one of {levels}")
    yy = (y.astype(str) == str(positive)).astype(float)
    try:
        fit = sm.Logit(yy, x).fit(disp=0, maxiter=200)
    except Exception as e:   # perfect separation, singular matrix
        raise StatError(f"the model could not be fitted: {type(e).__name__}") from None
    if not fit.mle_retvals.get("converged", True):
        warnings.append("the fit did not converge; estimates are unreliable")
    return {"n": int(fit.nobs), "positive": str(positive), "pseudo_r_squared": num(fit.prsquared),
            "llr_p_value": num(fit.llr_pvalue), "coefficients": _coefficients(fit, odds=True)}


def power_t_test(df, columns, p, warnings) -> dict:
    from statsmodels.stats.power import TTestIndPower
    d = _float(p, "effect_size", lo=0)
    n = _float(p, "n", lo=1)
    alpha = _float(p, "alpha", 0.05, lo=0, hi=1)
    alt = {"two-sided": "two-sided", "less": "smaller", "greater": "larger"}[_alt(p)]
    power = TTestIndPower().power(effect_size=d, nobs1=n, alpha=alpha, ratio=1.0, alternative=alt)
    return {"power": num(power), "effect_size": num(d), "n_per_group": num(n), "alpha": num(alpha)}


def sample_size_t_test(df, columns, p, warnings) -> dict:
    from statsmodels.stats.power import TTestIndPower
    d = _float(p, "effect_size", lo=0)
    power = _float(p, "power", 0.8, lo=0, hi=1)
    alpha = _float(p, "alpha", 0.05, lo=0, hi=1)
    alt = {"two-sided": "two-sided", "less": "smaller", "greater": "larger"}[_alt(p)]
    n = TTestIndPower().solve_power(effect_size=d, power=power, alpha=alpha, ratio=1.0, alternative=alt)
    return {"n_per_group": math.ceil(float(n)), "effect_size": num(d), "power": num(power), "alpha": num(alpha)}


def multiple_comparison_correction(df, columns, p, warnings) -> dict:
    from statsmodels.stats.multitest import multipletests
    values = _list(p, "p_values")
    if not values or not all(0 <= v <= 1 for v in values):
        raise StatError("p_values must be a non-empty list of numbers between 0 and 1")
    method = str(p.get("method", "holm"))
    if method not in CORRECTIONS:
        raise StatError(f"method must be one of {sorted(CORRECTIONS)}")
    alpha = _float(p, "alpha", 0.05, lo=0, hi=1)
    reject, adjusted, _, _ = multipletests(values, alpha=alpha, method=method)
    return {"method": method, "alpha": num(alpha), "adjusted_p_values": [num(v) for v in adjusted],
            "reject": [bool(r) for r in reject]}


FUNCTIONS = {f.__name__: f for f in (
    descriptive, shapiro_wilk, levene, t_test_independent, welch_t_test, t_test_paired, mann_whitney_u,
    wilcoxon_signed_rank, one_way_anova, kruskal_wallis, chi_square_independence, fisher_exact,
    pearson_correlation, spearman_correlation, linear_regression, logistic_regression, power_t_test,
    sample_size_t_test, multiple_comparison_correction)}


def compute(function: str, data: DataFile | None, columns: list[str], parameters: dict
            ) -> tuple[dict, list[str]]:
    """Runs one function. Raises StatError for a call the model can correct."""
    fn = FUNCTIONS.get(function)
    if fn is None:
        raise StatError(f"unknown function {function!r}")
    warnings: list[str] = []
    df = frame(data) if data is not None else None
    with np.errstate(all="ignore"):
        try:
            result = fn(df, list(columns), dict(parameters), warnings)
        except StatError:
            raise
        except (ValueError, ZeroDivisionError, np.linalg.LinAlgError) as e:
            raise StatError(f"{function} could not be computed on this data: {e}"[:300]) from None
    return result, warnings
