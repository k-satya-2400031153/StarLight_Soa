"""Dataset loader for StarLight SOA ML training.

Supports real Kaggle CSVs placed in `ml-training/data/`:
  - `hotel_bookings.csv` (jessemostipak/hotel-booking-demand)
  - `tripadvisor_hotel_reviews.csv` (andrewmvd/trip-advisor-hotel-reviews)
    or `Hotel_Reviews.csv` (jiashenliu/515k-hotel-reviews-data-in-europe)

If a CSV is not present locally, generates a realistic schema-matched synthetic
dataset and explicitly logs `[DATA_SOURCE: SYNTHETIC]`.
"""

from __future__ import annotations

from pathlib import Path
from typing import Tuple

import numpy as np
import pandas as pd

TABULAR_FEATURES = [
    "lead_time_days",
    "stay_nights",
    "guests",
    "arrival_month",
    "is_weekend",
    "occupancy_ratio",
    "room_tier",
    "base_price_inr",
    "has_promo",
    "previous_cancellations",
]

MONTH_MAP = {
    "January": 1, "February": 2, "March": 3, "April": 4,
    "May": 5, "June": 6, "July": 7, "August": 8,
    "September": 9, "October": 10, "November": 11, "December": 12,
}


def load_booking_demand_data(data_dir: Path, synthetic_rows: int = 25000, seed: int = 42) -> Tuple[pd.DataFrame, str]:
    csv_path = data_dir / "hotel_bookings.csv"
    if csv_path.exists():
        print(f"[DATA_SOURCE: REAL] Loading Kaggle Hotel Booking Demand from {csv_path}")
        raw = pd.read_csv(csv_path)
        raw = raw[raw["adr"].notna() & (raw["adr"] > 10) & (raw["adr"] < 2000)].copy()

        stay_nights = (raw["stays_in_weekend_nights"].fillna(0) + raw["stays_in_week_nights"].fillna(0)).clip(1, 30)
        guests = (raw["adults"].fillna(1) + raw["children"].fillna(0) + raw["babies"].fillna(0)).clip(1, 8)
        arrival_month = raw["arrival_date_month"].map(MONTH_MAP).fillna(6).astype(int)
        is_weekend = (raw["stays_in_weekend_nights"].fillna(0) > 0).astype(int)

        # Map hotel / reserved_room_type to StarLight's 4 room tiers (1=DELUXE..4=PENTHOUSE)
        tier_map = {"A": 1, "B": 1, "C": 2, "D": 2, "E": 3, "F": 3, "G": 4, "H": 4}
        room_tier = raw["reserved_room_type"].map(tier_map).fillna(1).astype(int)

        # Estimate seasonal occupancy ratio from monthly booking volume
        month_counts = arrival_month.value_counts()
        occ = arrival_month.map(month_counts / month_counts.max()).clip(0.25, 0.98)

        # Scale ADR to StarLight INR band & compute relative price multiplier around tier median
        tier_medians = raw.groupby(room_tier)["adr"].transform("median").clip(lower=30.0)
        multiplier = (raw["adr"] / tier_medians).clip(0.75, 1.50)
        base_price_map = {1: 18500.0, 2: 45000.0, 3: 60000.0, 4: 95000.0}
        base_price_inr = room_tier.map(base_price_map)

        df = pd.DataFrame({
            "lead_time_days": raw["lead_time"].fillna(0).clip(0, 365).astype(np.float32),
            "stay_nights": stay_nights.astype(np.float32),
            "guests": guests.astype(np.float32),
            "arrival_month": arrival_month.astype(np.float32),
            "is_weekend": is_weekend.astype(np.float32),
            "occupancy_ratio": occ.astype(np.float32),
            "room_tier": room_tier.astype(np.float32),
            "base_price_inr": base_price_inr.astype(np.float32),
            "has_promo": (raw["market_segment"].isin(["Online TA", "Groups"])).astype(np.float32),
            "previous_cancellations": raw["previous_cancellations"].fillna(0).clip(0, 10).astype(np.float32),
            "is_canceled": raw["is_canceled"].astype(int),
            "price_multiplier": multiplier.astype(np.float32),
        })
        return df, "REAL"

    print(f"[DATA_SOURCE: SYNTHETIC] {csv_path} not found; generating {synthetic_rows} schema-matched booking rows")
    rng = np.random.default_rng(seed)
    n = synthetic_rows

    arrival_month = rng.integers(1, 13, size=n)
    # Peak hospitality months: Nov-Feb & Jun-Jul
    seasonal_occ = np.array([0.82, 0.78, 0.60, 0.55, 0.58, 0.74, 0.76, 0.62, 0.54, 0.68, 0.85, 0.94])
    occupancy_ratio = np.clip(seasonal_occ[arrival_month - 1] + rng.normal(0.0, 0.10, size=n), 0.15, 0.99)

    lead_time_days = np.clip(rng.gamma(shape=1.6, scale=35.0, size=n), 0, 365).astype(np.float32)
    stay_nights = np.clip(rng.poisson(lam=2.4, size=n) + 1, 1, 14).astype(np.float32)
    room_tier = rng.choice([1, 2, 3, 4], size=n, p=[0.42, 0.28, 0.20, 0.10]).astype(np.float32)
    base_price_lookup = np.array([0.0, 18500.0, 45000.0, 58000.0, 95000.0])
    base_price_inr = base_price_lookup[room_tier.astype(int)] * rng.uniform(0.92, 1.08, size=n)
    guests = np.clip(rng.integers(1, 3, size=n) + (room_tier >= 3).astype(int) * rng.integers(0, 3, size=n), 1, 6)
    is_weekend = rng.binomial(1, 0.42, size=n)
    has_promo = rng.binomial(1, 0.35, size=n)
    previous_cancellations = rng.choice([0, 1, 2, 3, 4], size=n, p=[0.74, 0.15, 0.06, 0.03, 0.02])

    # Realistic dynamic pricing multiplier (demand surge + weekend + last-minute scarcity - early-bird discount)
    peak_season = np.isin(arrival_month, [11, 12, 1, 2]).astype(np.float32)
    last_minute = (lead_time_days <= 5).astype(np.float32)
    early_bird = (lead_time_days >= 60).astype(np.float32)
    multiplier = (
        0.88
        + 0.36 * occupancy_ratio
        + 0.09 * is_weekend
        + 0.07 * peak_season
        + 0.08 * last_minute * (occupancy_ratio > 0.65)
        - 0.09 * early_bird
        - 0.04 * (stay_nights >= 5).astype(np.float32)
        + 0.02 * (room_tier - 1)
        + rng.normal(0.0, 0.025, size=n)
    )
    multiplier = np.clip(multiplier, 0.78, 1.48).astype(np.float32)

    # Realistic imbalanced cancellation probability (~31% positive rate)
    cancel_logit = (
        -2.25
        + 0.013 * lead_time_days
        + 1.05 * previous_cancellations
        + 0.65 * occupancy_ratio
        + 0.18 * (stay_nights >= 6).astype(np.float32)
        - 0.45 * has_promo
        - 0.25 * is_weekend
        - 0.12 * (room_tier >= 3).astype(np.float32)
        + rng.normal(0.0, 0.45, size=n)
    )
    cancel_prob = 1.0 / (1.0 + np.exp(-cancel_logit))
    is_canceled = (rng.uniform(0.0, 1.0, size=n) < cancel_prob).astype(int)

    df = pd.DataFrame({
        "lead_time_days": lead_time_days,
        "stay_nights": stay_nights.astype(np.float32),
        "guests": guests.astype(np.float32),
        "arrival_month": arrival_month.astype(np.float32),
        "is_weekend": is_weekend.astype(np.float32),
        "occupancy_ratio": occupancy_ratio.astype(np.float32),
        "room_tier": room_tier.astype(np.float32),
        "base_price_inr": base_price_inr.astype(np.float32),
        "has_promo": has_promo.astype(np.float32),
        "previous_cancellations": previous_cancellations.astype(np.float32),
        "is_canceled": is_canceled,
        "price_multiplier": multiplier,
    })
    return df, "SYNTHETIC"


ASPECT_PHRASES = {
    "cleanliness": {
        "pos": [
            "Spotless rooms and gleaming marble bathrooms.",
            "Housekeeping kept the linens fresh and impeccably clean.",
            "Super tidy suite with zero dust and fresh towels daily.",
            "Pristine hygiene throughout the pool and bedroom.",
        ],
        "mid": [
            "Room was reasonably clean though corners could be sharper.",
            "Cleanliness was decent for a busy weekend stay.",
            "Bathroom was tidy overall with minor wear.",
        ],
        "neg": [
            "Dust on the nightstand and stained bathroom towels.",
            "Room smelled stale and housekeeping missed cleaning twice.",
            "Dirty floor and mold near the shower drain.",
            "Poor cleanliness; found hair on the pillowcases.",
        ],
    },
    "service": {
        "pos": [
            "Warm, attentive staff and lightning-fast check-in.",
            "Concierge went above and beyond for our anniversary.",
            "Room service arrived hot within 15 minutes with smiling staff.",
            "Butler service was thoughtful, polite, and seamless.",
        ],
        "mid": [
            "Front desk staff were polite though check-in took 20 minutes.",
            "Service was average—helpful when asked but not proactive.",
            "Room service was okay, slightly slow during dinner rush.",
        ],
        "neg": [
            "Rude reception staff and ignored maintenance requests.",
            "Waited over an hour at check-in with zero apology.",
            "Unresponsive room service and unhelpful front desk.",
            "Terrible hospitality; staff seemed annoyed by simple questions.",
        ],
    },
    "location": {
        "pos": [
            "Breathtaking oceanfront location steps from the beach.",
            "Prime central location near sunset decks and restaurants.",
            "Stunning skyline views and effortless airport access.",
            "Peaceful tropical setting right next to the lagoon.",
        ],
        "mid": [
            "Location is fine, about a 15-minute cab ride to the beach.",
            "Quiet neighborhood though slightly far from city nightlife.",
            "Decent view from the balcony, standard accessibility.",
        ],
        "neg": [
            "Noisy construction site right outside the window all night.",
            "Isolated location far from attractions and hard to find cabs.",
            "Blocked view facing a loud parking alley.",
            "Terrible location with heavy traffic noise until 2 AM.",
        ],
    },
    "value": {
        "pos": [
            "Outstanding value for the luxury amenities and breakfast included.",
            "Worth every rupee—transparent pricing with zero hidden fees.",
            "Great deal with the promo discount for such a spacious villa.",
            "Unbeatable value compared to neighboring five-star resorts.",
        ],
        "mid": [
            "Fairly priced for peak season, neither cheap nor outrageous.",
            "Decent value overall though dining prices were steep.",
            "Reasonable cost for the room size and comfort.",
        ],
        "neg": [
            "Way overpriced for what you get and hidden resort fees.",
            "Poor value for money; tiny room at penthouse prices.",
            "Not worth the high nightly rate—expected much better quality.",
            "Rip-off pricing for outdated furniture and paid Wi-Fi.",
        ],
    },
}

SPAM_TEMPLATES = [
    "BUY CHEAP FOLLOWERS NOW!!! Visit http://promo-spam-deals.biz/win $$$ FREE GIFT CARD",
    "Earn $5000/week working from home! Click bit.ly/fast-cash-now WhatsApp +99-9999999",
    "asdfghjkl qwerty 12345 test test test aaaaaaaa bbbbbbbb",
    "BEST CRYPTO CASINO BONUS 500% DEPOSIT MATCH -> www.win-big-slots.xyz CLICK HERE",
    "FREE IPHONE 17 PRO MAX CLAIM NOW LIMITED OFFER bit.ly/free-prize-claim!!!",
    "Contact seo-rank-boost@spammail.net for #1 Google ranking guaranteed cheap packages",
    "!!!!! ..... ????? ok ok ok ok ok ok ok",
]


def _weak_aspect_score(text: str, base_rating: float, pos_words: tuple[str, ...], neg_words: tuple[str, ...]) -> float:
    low = text.lower()
    score = base_rating
    for w in pos_words:
        if w in low:
            score += 0.35
    for w in neg_words:
        if w in low:
            score -= 0.55
    return float(np.clip(score, 1.0, 5.0))


def load_reviews_data(data_dir: Path, synthetic_rows: int = 4000, max_real_rows: int = 12000, seed: int = 42) -> Tuple[pd.DataFrame, str]:
    ta_path = data_dir / "tripadvisor_hotel_reviews.csv"
    eu_path = data_dir / "Hotel_Reviews.csv"

    if ta_path.exists() or eu_path.exists():
        path = ta_path if ta_path.exists() else eu_path
        print(f"[DATA_SOURCE: REAL] Loading Kaggle Hotel Reviews from {path}")
        raw = pd.read_csv(path)
        if ta_path.exists():
            texts = raw["Review"].astype(str)
            ratings = raw["Rating"].astype(float).clip(1.0, 5.0)
        else:
            texts = (raw["Positive_Review"].fillna("") + " " + raw["Negative_Review"].fillna("")).str.strip()
            ratings = (raw["Reviewer_Score"].astype(float) / 2.0).clip(1.0, 5.0)

        sample = pd.DataFrame({"text": texts, "rating": ratings}).dropna()
        sample = sample[sample["text"].str.len() > 15].sample(
            n=min(len(sample), max_real_rows), random_state=seed
        ).reset_index(drop=True)

        rows = []
        for _, r in sample.iterrows():
            txt = r["text"][:600]
            base = float(r["rating"])
            rows.append({
                "text": txt,
                "cleanliness": _weak_aspect_score(txt, base, ("clean", "spotless", "tidy", "fresh"), ("dirty", "stain", "mold", "dust", "smell")),
                "service": _weak_aspect_score(txt, base, ("staff", "friendly", "helpful", "polite", "concierge"), ("rude", "slow", "unhelpful", "ignored")),
                "location": _weak_aspect_score(txt, base, ("location", "view", "beach", "central", "walk"), ("noisy", "far", "construction", "isolated")),
                "value": _weak_aspect_score(txt, base, ("value", "worth", "affordable", "deal"), ("overpriced", "expensive", "rip", "fee")),
                "is_spam": 0,
            })
        # Append labeled spam examples so spam detector has balanced positive supervision
        rng = np.random.default_rng(seed)
        spam_n = max(250, int(len(rows) * 0.10))
        for _ in range(spam_n):
            tpl = SPAM_TEMPLATES[int(rng.integers(0, len(SPAM_TEMPLATES)))]
            rows.append({"text": tpl, "cleanliness": 1.0, "service": 1.0, "location": 1.0, "value": 1.0, "is_spam": 1})
        return pd.DataFrame(rows).sample(frac=1.0, random_state=seed).reset_index(drop=True), "REAL"

    print(f"[DATA_SOURCE: SYNTHETIC] No Kaggle reviews CSV in {data_dir}; generating {synthetic_rows} multi-aspect reviews")
    rng = np.random.default_rng(seed)
    rows = []
    spam_count = int(synthetic_rows * 0.12)
    genuine_count = synthetic_rows - spam_count

    buckets = [("neg", (1.2, 2.3)), ("mid", (2.8, 3.7)), ("pos", (4.1, 5.0))]
    openers = [
        "Stayed here for a long weekend.",
        "Booked a suite for a family getaway.",
        "Business trip stay at Starlight Stays.",
        "Honeymoon vacation at this resort.",
        "Quick two-night trip with friends.",
    ]

    for _ in range(genuine_count):
        # Pick correlated yet distinct per-aspect sentiment buckets
        overall_bias = rng.choice([0, 1, 2], p=[0.22, 0.28, 0.50])
        scores = {}
        sentences = [openers[int(rng.integers(0, len(openers)))]]
        aspects = ["cleanliness", "service", "location", "value"]
        rng.shuffle(aspects)
        for asp in aspects:
            if rng.random() < 0.65:
                b_idx = overall_bias
            else:
                b_idx = int(rng.integers(0, 3))
            b_name, (lo, hi) = buckets[b_idx]
            scores[asp] = round(float(rng.uniform(lo, hi)), 2)
            pool = ASPECT_PHRASES[asp][b_name]
            sentences.append(pool[int(rng.integers(0, len(pool)))])
        rows.append({
            "text": " ".join(sentences),
            "cleanliness": scores["cleanliness"],
            "service": scores["service"],
            "location": scores["location"],
            "value": scores["value"],
            "is_spam": 0,
        })

    spam_suffixes = ["ACT NOW", "100% FREE", "LIMITED TIME", "DM ME", "CLICK LINK", "NO SCAM"]
    for _ in range(spam_count):
        base_spam = SPAM_TEMPLATES[int(rng.integers(0, len(SPAM_TEMPLATES)))]
        suf = spam_suffixes[int(rng.integers(0, len(spam_suffixes)))]
        rows.append({
            "text": f"{base_spam} {suf} #{int(rng.integers(10, 999))}",
            "cleanliness": 1.0,
            "service": 1.0,
            "location": 1.0,
            "value": 1.0,
            "is_spam": 1,
        })

    return pd.DataFrame(rows).sample(frac=1.0, random_state=seed).reset_index(drop=True), "SYNTHETIC"
