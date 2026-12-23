import { useState, useEffect, useRef } from 'react';
import { bookingService, mlService } from '../api/services';
import { useAuth } from '../context/AuthContext';

export default function BookingModal({ isOpen, onClose, room, onSuccess, initialPromo = '' }) {
  const { user } = useAuth();
  const [loading, setLoading] = useState(false);
  const [success, setSuccess] = useState(false);
  const [error, setError] = useState('');
  const [aiPricing, setAiPricing] = useState(null);
  const idempotencyKeyRef = useRef(null);
  const [promos, setPromos] = useState([
    { code: 'EARLY30', discountPercent: 30, label: 'Early Bird — 30% Off' },
    { code: 'STARLIGHT15', discountPercent: 15, label: 'Starlight Privilege — 15% Off' },
    { code: 'VIP10', discountPercent: 10, label: 'VIP Perk — 10% Off' },
  ]);
  const [promoCode, setPromoCode] = useState(initialPromo);

  const [dates, setDates] = useState({
    checkIn: '',
    checkOut: '',
    guests: 1,
  });

  useEffect(() => {
    if (isOpen) {
      setPromoCode(initialPromo || '');
      setError('');
      setAiPricing(null);
      idempotencyKeyRef.current = typeof crypto !== 'undefined' && crypto.randomUUID
        ? `bk-${crypto.randomUUID()}`
        : `bk-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
      bookingService.getPromos().then((list) => {
        if (Array.isArray(list) && list.length > 0) setPromos(list);
      }).catch(() => {});
    }
  }, [isOpen, initialPromo]);

  const today = new Date().toISOString().split('T')[0];

  const handleChange = (e) => {
    setDates({ ...dates, [e.target.name]: e.target.value });
    setError('');
  };

  const calculateNights = () => {
    if (!dates.checkIn || !dates.checkOut) return 0;
    const diff = new Date(dates.checkOut) - new Date(dates.checkIn);
    return Math.max(0, Math.ceil(diff / (1000 * 60 * 60 * 24)));
  };

  const nights = calculateNights();
  const effectiveNightlyRate = aiPricing?.final_price || room?.pricePerNight || 0;
  const subtotal = nights * effectiveNightlyRate;
  const taxes = Math.round(subtotal * 0.18);
  const grossTotal = subtotal + taxes;

  useEffect(() => {
    let active = true;
    if (!isOpen || !room?.pricePerNight || !dates.checkIn || nights < 1) {
      setAiPricing(null);
      return;
    }
    const checkInDate = new Date(dates.checkIn);
    const leadDays = Math.max(0, Math.round((checkInDate - new Date()) / (1000 * 60 * 60 * 24)));
    const isWeekend = [0, 5, 6].includes(checkInDate.getDay());
    const occ = room.totalRooms > 0 && room.totalRooms < 100000
      ? Math.max(0.1, Math.min(0.98, 1 - (room.roomsLeft / room.totalRooms)))
      : 0.72;
    mlService.predictPricing({
      room_type: room.type || 'DELUXE',
      base_price: room.pricePerNight,
      lead_time_days: leadDays,
      stay_nights: nights,
      guests: Number(dates.guests) || 1,
      arrival_month: checkInDate.getMonth() + 1,
      is_weekend: isWeekend,
      occupancy_ratio: occ,
      has_promo: Boolean(promoCode.trim()),
      previous_cancellations: 0,
    }).then((quote) => {
      if (active && quote && typeof quote.multiplier === 'number') setAiPricing(quote);
    });
    return () => { active = false; };
  }, [isOpen, room?.id, dates.checkIn, dates.checkOut, dates.guests, promoCode, nights]);

  const matchedPromo = promos.find(
    (p) => p.code.toUpperCase() === promoCode.trim().toUpperCase()
  );
  const discountAmount = matchedPromo ? Math.round(grossTotal * (matchedPromo.discountPercent / 100)) : 0;
  const finalTotal = Math.max(0, grossTotal - discountAmount);

  const formatPrice = (price) => {
    return new Intl.NumberFormat('en-IN', {
      style: 'currency',
      currency: 'INR',
      maximumFractionDigits: 0,
    }).format(price);
  };

  const handleConfirm = async () => {
    if (!dates.checkIn || !dates.checkOut) {
      setError('Please select check-in and check-out dates');
      return;
    }
    if (nights < 1) {
      setError('Check-out must be after check-in');
      return;
    }
    if (promoCode.trim() && !matchedPromo) {
      setError(`Invalid promo code "${promoCode.trim()}". Try EARLY30, STARLIGHT15, or VIP10.`);
      return;
    }

    setLoading(true);
    setError('');

    try {
      const booking = await bookingService.create({
        roomId: room.id,
        userId: user?.username,
        checkIn: dates.checkIn,
        checkOut: dates.checkOut,
        guests: Number(dates.guests),
        totalPrice: grossTotal,
        promoCode: matchedPromo ? matchedPromo.code : null,
      }, idempotencyKeyRef.current);

      setSuccess(true);
      setTimeout(() => {
        onSuccess?.(booking);
        setSuccess(false);
        setDates({ checkIn: '', checkOut: '', guests: 1 });
        setPromoCode('');
        onClose();
      }, 1500);
    } catch (err) {
      setError(err.message || 'Booking failed. Please try again.');
    } finally {
      setLoading(false);
    }
  };

  if (!isOpen || !room) return null;

  return (
    <div
      className="fixed inset-0 z-[100] flex items-center justify-center p-4"
      onClick={onClose}
    >
      <div className="absolute inset-0 bg-navy-950/80 backdrop-blur-sm animate-fade-in" />

      <div
        className="relative w-full max-w-lg max-h-[92vh] overflow-y-auto animate-scale-in"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="glass-dark rounded-3xl shadow-modal overflow-hidden">
          <div className="h-2 bg-gradient-gold" />

          {success ? (
            <div className="p-12 text-center animate-scale-in">
              <div className="w-20 h-20 rounded-full bg-emerald-500/20 flex items-center justify-center mx-auto mb-6">
                <svg className="w-10 h-10 text-emerald-400" fill="none" viewBox="0 0 24 24" stroke="currentColor">
                  <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M5 13l4 4L19 7" />
                </svg>
              </div>
              <h3 className="text-2xl font-semibold text-white mb-2" style={{ fontFamily: 'var(--font-heading)' }}>
                Reservation Confirmed!
              </h3>
              <p className="text-white/50 text-sm">
                Your booking for {room.name} has been confirmed and inventory updated.
              </p>
            </div>
          ) : (
            <div className="p-6 sm:p-8">
              <button
                onClick={onClose}
                className="absolute top-6 right-6 w-8 h-8 rounded-full flex items-center justify-center text-white/40 hover:text-white hover:bg-white/10 transition-all"
              >
                <svg className="w-5 h-5" fill="none" viewBox="0 0 24 24" stroke="currentColor">
                  <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M6 18L18 6M6 6l12 12" />
                </svg>
              </button>

              <h2 className="text-xl font-semibold text-white mb-6" style={{ fontFamily: 'var(--font-heading)' }}>
                Complete Your Reservation
              </h2>

              {/* Room Summary */}
              <div className="flex gap-4 p-4 rounded-xl bg-white/5 border border-white/10 mb-6">
                <img
                  src={room.image || '/images/room-deluxe.jpg'}
                  alt={room.name}
                  onError={(e) => {
                    e.currentTarget.onerror = null;
                    e.currentTarget.src = '/images/room-villa.jpg';
                  }}
                  className="w-24 h-20 rounded-lg object-cover"
                />
                <div className="flex-1 min-w-0">
                  <p className="text-gold-400 text-xs font-semibold uppercase tracking-wider">
                    {room.type}
                  </p>
                  <h4 className="text-white font-medium truncate">{room.name}</h4>
                  <p className="text-white/40 text-sm mt-1">
                    {room.location} · {room.roomsLeft >= 100000 ? 'Unlimited availability' : `${room.roomsLeft} left`}
                  </p>
                </div>
                <div className="text-right">
                  <p className="text-white font-bold" style={{ fontFamily: 'var(--font-heading)' }}>
                    {formatPrice(room.pricePerNight)}
                  </p>
                  <p className="text-white/40 text-xs">per night</p>
                </div>
              </div>

              {/* Date Inputs */}
              <div className="grid grid-cols-2 gap-4 mb-4">
                <div>
                  <label className="block text-[11px] text-gold-300 uppercase tracking-wider mb-1.5 font-semibold">Check-in</label>
                  <input
                    type="date"
                    name="checkIn"
                    value={dates.checkIn}
                    onChange={handleChange}
                    min={today}
                    className="w-full px-4 py-3 rounded-xl bg-white/5 border border-white/10 text-white text-sm focus:outline-none focus:border-gold-400 transition-all"
                  />
                </div>
                <div>
                  <label className="block text-[11px] text-gold-300 uppercase tracking-wider mb-1.5 font-semibold">Check-out</label>
                  <input
                    type="date"
                    name="checkOut"
                    value={dates.checkOut}
                    onChange={handleChange}
                    min={dates.checkIn || today}
                    className="w-full px-4 py-3 rounded-xl bg-white/5 border border-white/10 text-white text-sm focus:outline-none focus:border-gold-400 transition-all"
                  />
                </div>
              </div>

              {/* Guests & Promo Code */}
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-4 mb-4">
                <div>
                  <label className="block text-[11px] text-gold-300 uppercase tracking-wider mb-1.5 font-semibold">Guests</label>
                  <select
                    name="guests"
                    value={dates.guests}
                    onChange={handleChange}
                    className="w-full px-4 py-3 rounded-xl bg-white/5 border border-white/10 text-white text-sm focus:outline-none focus:border-gold-400 transition-all cursor-pointer"
                  >
                    {[...Array(room.maxGuests || 2)].map((_, i) => (
                      <option key={i + 1} value={i + 1} className="bg-navy-900">
                        {i + 1} {i === 0 ? 'Guest' : 'Guests'}
                      </option>
                    ))}
                  </select>
                </div>
                <div>
                  <label className="block text-[11px] text-gold-300 uppercase tracking-wider mb-1.5 font-semibold">Promo Code</label>
                  <input
                    type="text"
                    placeholder="e.g. EARLY30"
                    value={promoCode}
                    onChange={(e) => { setPromoCode(e.target.value); setError(''); }}
                    className="w-full px-4 py-3 rounded-xl bg-white/5 border border-white/10 text-white text-sm uppercase focus:outline-none focus:border-gold-400 transition-all"
                  />
                </div>
              </div>

              {/* Quick Promo Chips */}
              <div className="flex flex-wrap gap-2 mb-6">
                {promos.map((p) => (
                  <button
                    key={p.code}
                    type="button"
                    onClick={() => { setPromoCode(p.code); setError(''); }}
                    className={`px-3 py-1 rounded-full text-xs font-medium border transition-all ${
                      promoCode.trim().toUpperCase() === p.code
                        ? 'bg-gold-400/20 text-gold-300 border-gold-400'
                        : 'bg-white/5 text-white/60 border-white/10 hover:text-white'
                    }`}
                  >
                    {p.code} ({p.discountPercent}% off)
                  </button>
                ))}
              </div>

              {/* Price Breakdown */}
              {nights > 0 && (
                <div className="p-4 rounded-xl bg-white/3 border border-white/5 mb-6 space-y-2 animate-fade-in">
                  {aiPricing && (
                    <div className="p-2.5 rounded-lg bg-gold-400/10 border border-gold-400/25 mb-2 space-y-1.5">
                      <div className="flex items-center justify-between text-xs">
                        <span className="text-gold-300 font-semibold">
                          AI Dynamic Price ({aiPricing.multiplier.toFixed(2)}x · {aiPricing.reason_tag.replace(/_/g, ' ')})
                        </span>
                        <span className="text-white/50 font-mono text-[10px]">ONNX CPU</span>
                      </div>
                      {Array.isArray(aiPricing.top_features) && aiPricing.top_features.length > 0 && (
                        <div className="flex flex-wrap gap-1.5">
                          {aiPricing.top_features.map((f) => (
                            <span
                              key={f.feature}
                              className="px-2 py-0.5 rounded bg-white/5 text-[10px] text-white/70 border border-white/10"
                            >
                              {f.label}: {f.impact >= 0 ? `+${f.impact.toFixed(2)}` : f.impact.toFixed(2)}
                            </span>
                          ))}
                        </div>
                      )}
                    </div>
                  )}
                  <div className="flex justify-between text-sm">
                    <span className="text-white/50">{formatPrice(effectiveNightlyRate)} × {nights} night{nights > 1 ? 's' : ''}</span>
                    <span className="text-white/70">{formatPrice(subtotal)}</span>
                  </div>
                  <div className="flex justify-between text-sm">
                    <span className="text-white/50">Taxes &amp; Fees (18% GST)</span>
                    <span className="text-white/70">{formatPrice(taxes)}</span>
                  </div>
                  {discountAmount > 0 && (
                    <div className="flex justify-between text-sm text-emerald-400">
                      <span>Promo Discount ({matchedPromo.code} — {matchedPromo.discountPercent}%)</span>
                      <span>-{formatPrice(discountAmount)}</span>
                    </div>
                  )}
                  <div className="border-t border-white/10 pt-2 mt-2 flex justify-between">
                    <span className="text-white font-semibold">Total</span>
                    <span className="text-gold-400 font-bold text-lg" style={{ fontFamily: 'var(--font-heading)' }}>
                      {formatPrice(finalTotal)}
                    </span>
                  </div>
                </div>
              )}

              {error && (
                <div className="mb-4 p-3 rounded-xl bg-red-500/10 border border-red-500/20 text-red-400 text-sm animate-slide-down">
                  {error}
                </div>
              )}

              <button
                onClick={handleConfirm}
                disabled={loading || !nights}
                className="btn-gold w-full !py-4 !text-base flex items-center justify-center gap-2"
              >
                {loading ? 'Processing Reservation...' : 'Confirm Reservation'}
              </button>

              <p className="text-center text-white/25 text-xs mt-3">
                Free cancellation up to 48 hours before check-in
              </p>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
