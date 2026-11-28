import { useState, useEffect } from 'react';
import { roomService, bookingService } from '../api/services';
import RoomCard from '../components/RoomCard';
import BookingModal from '../components/BookingModal';
import RoomReviewsModal from '../components/RoomReviewsModal';
import { useAuth } from '../context/AuthContext';

export default function Offers({ onLoginClick }) {
  const { isAuthenticated } = useAuth();
  const [rooms, setRooms] = useState([]);
  const [promos, setPromos] = useState([
    { code: 'EARLY30', discountPercent: 30, label: 'Early Bird Special — 30% Off' },
    { code: 'STARLIGHT15', discountPercent: 15, label: 'Starlight Privilege — 15% Off' },
    { code: 'VIP10', discountPercent: 10, label: 'Member Instant Perk — 10% Off' },
  ]);
  const [selectedPromo, setSelectedPromo] = useState('EARLY30');
  const [loading, setLoading] = useState(true);
  const [bookingRoom, setBookingRoom] = useState(null);
  const [reviewsRoom, setReviewsRoom] = useState(null);

  const fetchRooms = async () => {
    try {
      const allRooms = await roomService.getAll();
      setRooms(allRooms.filter((r) => r.available && r.roomsLeft > 0));
    } catch (err) {
      console.error('Failed to fetch rooms:', err);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchRooms();
    bookingService.getPromos().then((list) => {
      if (Array.isArray(list) && list.length > 0) setPromos(list);
    }).catch(() => {});
  }, []);

  const handleBookNow = (room) => {
    if (!isAuthenticated) {
      onLoginClick('login');
      return;
    }
    setBookingRoom(room);
  };

  return (
    <div className="min-h-screen bg-navy-950">
      <div style={{ paddingTop: '8rem', paddingBottom: '2rem' }} className="px-4 sm:px-6 lg:px-8">
        <div className="max-w-7xl mx-auto text-center">
          <p className="text-gold-400 text-sm font-semibold uppercase tracking-[0.2em] mb-3">
            Limited Time Deals
          </p>
          <h1
            className="text-3xl sm:text-4xl lg:text-5xl font-bold text-white mb-4"
            style={{ fontFamily: 'var(--font-heading)' }}
          >
            Exclusive <span className="text-gradient-gold">Offers</span>
          </h1>
          <p className="text-white/50 max-w-2xl mx-auto text-base leading-relaxed text-center">
            Select a promo code below to auto-apply instant savings when reserving any available luxury stay.
          </p>
          <div className="w-20 h-1 bg-gradient-gold mx-auto mt-6 rounded-full" />
        </div>
      </div>

      {/* Interactive Promo Codes Banner */}
      <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8" style={{ marginBottom: '2.5rem' }}>
        <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
          {promos.map((p) => {
            const active = selectedPromo === p.code;
            return (
              <button
                key={p.code}
                type="button"
                onClick={() => setSelectedPromo(p.code)}
                className={`text-left rounded-2xl p-5 transition-all border ${
                  active
                    ? 'border-gold-400 bg-gold-400/15 shadow-gold'
                    : 'border-white/10 bg-white/5 hover:border-gold-400/50'
                }`}
              >
                <div className="flex items-center justify-between gap-2 mb-2">
                  <span className="px-3 py-1 rounded-full bg-gold-400/20 text-gold-300 font-mono text-xs font-bold">
                    {p.code}
                  </span>
                  <span className="text-emerald-400 text-xs font-semibold">
                    {active ? 'Active ✓' : 'Click to Apply'}
                  </span>
                </div>
                <p className="text-white font-semibold text-sm">{p.label}</p>
              </button>
            );
          })}
        </div>
      </div>

      <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8" style={{ paddingBottom: '5rem' }}>
        <p className="text-white/50 text-sm" style={{ marginBottom: '1.5rem' }}>
          {loading
            ? 'Loading offers...'
            : `${rooms.length} special offers available · Promo "${selectedPromo}" pre-selected`}
        </p>

        {loading ? (
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-8">
            {[...Array(3)].map((_, i) => (
              <div key={i} className="bg-navy-800/50 rounded-2xl overflow-hidden animate-pulse">
                <div style={{ height: '220px' }} className="bg-navy-700/50" />
                <div className="p-5 space-y-3">
                  <div className="h-3 bg-navy-700/50 rounded w-1/4" />
                  <div className="h-5 bg-navy-700/50 rounded w-3/4" />
                  <div className="h-3 bg-navy-700/50 rounded w-1/2" />
                  <div className="h-10 bg-navy-700/50 rounded" />
                </div>
              </div>
            ))}
          </div>
        ) : rooms.length === 0 ? (
          <div className="text-center" style={{ padding: '5rem 0' }}>
            <h3 className="text-xl text-white font-semibold mb-2" style={{ fontFamily: 'var(--font-heading)' }}>
              No Offers Available Right Now
            </h3>
            <p className="text-white/40 text-sm">
              Check back soon for exclusive deals on our luxury properties.
            </p>
          </div>
        ) : (
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-8">
            {rooms.map((room, index) => (
              <div
                key={room.id}
                className="animate-fade-in-up"
                style={{ animationDelay: `${index * 0.08}s`, opacity: 0 }}
              >
                <RoomCard room={room} onBookNow={handleBookNow} onViewReviews={setReviewsRoom} />
              </div>
            ))}
          </div>
        )}
      </div>

      <BookingModal
        isOpen={!!bookingRoom}
        onClose={() => setBookingRoom(null)}
        room={bookingRoom}
        initialPromo={selectedPromo}
        onSuccess={() => { setBookingRoom(null); fetchRooms(); }}
      />

      <RoomReviewsModal
        isOpen={!!reviewsRoom}
        onClose={() => setReviewsRoom(null)}
        room={reviewsRoom}
        onLoginClick={onLoginClick}
        onReviewUpdated={fetchRooms}
      />
    </div>
  );
}
