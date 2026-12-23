import { useState, useEffect } from 'react';
import { reviewService } from '../api/services';
import { useAuth } from '../context/AuthContext';

export default function RoomReviewsModal({ isOpen, onClose, room, onLoginClick, onReviewUpdated }) {
  const { user, isAuthenticated } = useAuth();
  const [reviews, setReviews] = useState([]);
  const [loading, setLoading] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState('');
  const [form, setForm] = useState({ rating: 5, title: '', comment: '' });

  useEffect(() => {
    if (isOpen && room?.id) {
      fetchReviews();
    }
  }, [isOpen, room?.id]);

  const fetchReviews = async () => {
    setLoading(true);
    setError('');
    try {
      const data = await reviewService.getByRoom(room.id);
      setReviews(Array.isArray(data) ? data : []);
    } catch (err) {
      setError('Could not load reviews.');
    } finally {
      setLoading(false);
    }
  };

  const handleSubmit = async (e) => {
    e.preventDefault();
    if (!isAuthenticated) {
      onClose();
      onLoginClick?.('login');
      return;
    }
    if (!form.title.trim() || !form.comment.trim()) {
      setError('Please enter both a review headline and comment.');
      return;
    }
    setSubmitting(true);
    setError('');
    try {
      await reviewService.create({
        roomId: room.id,
        rating: Number(form.rating),
        title: form.title.trim(),
        comment: form.comment.trim(),
      });
      setForm({ rating: 5, title: '', comment: '' });
      await fetchReviews();
      onReviewUpdated?.();
    } catch (err) {
      setError(err.message || 'Unable to submit review.');
    } finally {
      setSubmitting(false);
    }
  };

  const handleDelete = async (reviewId) => {
    try {
      await reviewService.remove(reviewId);
      await fetchReviews();
      onReviewUpdated?.();
    } catch (err) {
      setError(err.message || 'Unable to delete review.');
    }
  };

  if (!isOpen || !room) return null;

  return (
    <div className="fixed inset-0 z-[100] flex items-center justify-center p-4" onClick={onClose}>
      <div className="absolute inset-0 bg-navy-950/80 backdrop-blur-sm animate-fade-in" />

      <div
        className="relative w-full max-w-2xl max-h-[90vh] overflow-y-auto glass-dark rounded-3xl shadow-modal animate-scale-in"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="h-2 bg-gradient-gold" />

        <div className="p-6 sm:p-8 space-y-6">
          <div className="flex items-start justify-between gap-4">
            <div>
              <p className="text-gold-400 text-xs font-semibold uppercase tracking-wider">
                Guest Reviews &amp; Ratings
              </p>
              <h2 className="text-2xl font-bold text-white mt-1" style={{ fontFamily: 'var(--font-heading)' }}>
                {room.name}
              </h2>
              <p className="text-white/50 text-sm mt-1">
                {room.location} · ★ {room.rating || '5.0'} ({room.reviewCount || reviews.length} reviews)
              </p>
            </div>
            <button
              onClick={onClose}
              className="w-8 h-8 rounded-full flex items-center justify-center text-white/50 hover:text-white hover:bg-white/10"
            >
              ✕
            </button>
          </div>

          {/* Write a Review Form */}
          <form onSubmit={handleSubmit} className="p-5 rounded-2xl bg-white/5 border border-white/10 space-y-4">
            <div className="flex items-center justify-between flex-wrap gap-2">
              <h3 className="text-sm font-semibold text-white">Share Your Stay Experience</h3>
              <div className="flex items-center gap-1">
                {[1, 2, 3, 4, 5].map((star) => (
                  <button
                    key={star}
                    type="button"
                    onClick={() => setForm({ ...form, rating: star })}
                    className={`text-xl transition-transform hover:scale-110 ${
                      star <= form.rating ? 'text-gold-400' : 'text-white/20'
                    }`}
                  >
                    ★
                  </button>
                ))}
              </div>
            </div>

            <input
              type="text"
              placeholder="Headline (e.g., Stunning ocean sunrise)"
              value={form.title}
              onChange={(e) => setForm({ ...form, title: e.target.value })}
              className="w-full px-4 py-2.5 rounded-xl bg-navy-900/70 border border-white/10 text-white text-sm focus:outline-none focus:border-gold-400"
            />
            <textarea
              rows={3}
              placeholder="Tell future guests about the amenities, service, and stay..."
              value={form.comment}
              onChange={(e) => setForm({ ...form, comment: e.target.value })}
              className="w-full px-4 py-2.5 rounded-xl bg-navy-900/70 border border-white/10 text-white text-sm focus:outline-none focus:border-gold-400"
            />

            {error && (
              <div className="p-3 rounded-xl bg-red-500/10 border border-red-500/20 text-red-400 text-xs">
                {error}
              </div>
            )}

            <button type="submit" disabled={submitting} className="btn-gold !py-2.5 !px-6 text-sm">
              {submitting ? 'Submitting...' : isAuthenticated ? 'Submit Review' : 'Sign In to Review'}
            </button>
          </form>

          {/* Existing Reviews */}
          <div className="space-y-3">
            {loading ? (
              <p className="text-white/40 text-sm text-center py-6">Loading reviews...</p>
            ) : reviews.length === 0 ? (
              <p className="text-white/40 text-sm text-center py-6">
                No guest reviews posted yet — be the first to review {room.name}!
              </p>
            ) : (
              reviews.map((rev) => (
                <div key={rev.id} className="p-4 rounded-xl bg-white/[0.03] border border-white/10 space-y-2">
                  <div className="flex items-center justify-between gap-2 flex-wrap">
                    <div className="flex items-center gap-2 flex-wrap">
                      <span className="text-white font-semibold text-sm">{rev.username}</span>
                      {rev.verifiedStay && (
                        <span className="px-2 py-0.5 rounded-full text-[11px] bg-emerald-500/15 text-emerald-400 border border-emerald-500/30 font-medium">
                          Verified Stay ✓
                        </span>
                      )}
                      <span className="text-gold-400 text-xs">{'★'.repeat(rev.rating)}</span>
                    </div>
                    {(user?.username === rev.username || user?.role === 'ADMIN') && (
                      <button
                        onClick={() => handleDelete(rev.id)}
                        className="text-xs text-red-400 hover:text-red-300"
                      >
                        Delete
                      </button>
                    )}
                  </div>
                  <p className="text-white font-medium text-sm">{rev.title}</p>
                  <p className="text-white/60 text-xs leading-relaxed">{rev.comment}</p>
                  {rev.spamFlag && (
                    <span className="inline-block px-2 py-0.5 rounded-full text-[10px] font-semibold bg-red-500/15 text-red-400 border border-red-500/30">
                      AI Flagged: Potential Spam ({Math.round((rev.spamProbability || 0.5) * 100)}%)
                    </span>
                  )}
                  {(rev.mlEnriched || rev.cleanlinessScore != null) && (
                    <div className="grid grid-cols-2 sm:grid-cols-4 gap-2 pt-2 border-t border-white/5">
                      {[
                        { label: 'Cleanliness', val: rev.cleanlinessScore },
                        { label: 'Service', val: rev.serviceScore },
                        { label: 'Location', val: rev.locationScore },
                        { label: 'Value', val: rev.valueScore },
                      ].map((asp) => asp.val != null && (
                        <div key={asp.label} className="space-y-1">
                          <div className="flex justify-between text-[10px]">
                            <span className="text-white/50">{asp.label}</span>
                            <span className="text-gold-300 font-semibold">{Number(asp.val).toFixed(1)}/5</span>
                          </div>
                          <div className="h-1.5 rounded-full bg-white/10 overflow-hidden">
                            <div
                              className="h-full rounded-full bg-gradient-gold"
                              style={{ width: `${Math.min(100, Math.max(0, (Number(asp.val) / 5) * 100))}%` }}
                            />
                          </div>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              ))
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
