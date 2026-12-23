import { useState, useEffect } from 'react';
import { useNavigate } from 'react-router-dom';
import { bookingService, roomService, adminService, mlService } from '../api/services';
import { useAuth } from '../context/AuthContext';
import RoomReviewsModal from '../components/RoomReviewsModal';

export default function Dashboard() {
  const { user, isAuthenticated } = useAuth();
  const navigate = useNavigate();
  const isAdmin = user?.role === 'ADMIN';

  const [bookings, setBookings] = useState([]);
  const [loading, setLoading] = useState(true);
  const [activeTab, setActiveTab] = useState('active');
  const [cancelModal, setCancelModal] = useState(null);
  const [receiptModal, setReceiptModal] = useState(null);
  const [reviewRoom, setReviewRoom] = useState(null);
  const [cancelling, setCancelling] = useState(false);

  // Admin state (live synced with PostgreSQL & Gateway)
  const [adminRooms, setAdminRooms] = useState([]);
  const [adminUsers, setAdminUsers] = useState([]);
  const [adminBookings, setAdminBookings] = useState([]);
  const [demandAnalytics, setDemandAnalytics] = useState(null);
  const [simInput, setSimInput] = useState({ room_type: 'SUITE', base_price: 45000, lead_time_days: 45, occupancy_ratio: 0.85, previous_cancellations: 1 });
  const [simResult, setSimResult] = useState(null);
  const [adminMsg, setAdminMsg] = useState('');
  const [editingRoom, setEditingRoom] = useState(null);
  const [newRoom, setNewRoom] = useState({
    name: '',
    type: 'DELUXE',
    location: '',
    description: '',
    pricePerNight: 20000,
    maxGuests: 2,
    amenities: 'WiFi,Ocean View,Breakfast',
    image: '/images/room-deluxe.jpg',
    available: true,
    totalRooms: 5,
    roomsLeft: 5,
    rating: 4.8,
    reviewCount: 0,
  });

  useEffect(() => {
    if (!isAuthenticated) {
      navigate('/');
      return;
    }
    fetchBookings();
    if (isAdmin) {
      fetchAdminData();
    }
  }, [isAuthenticated, isAdmin]);

  const fetchBookings = async () => {
    setLoading(true);
    try {
      const data = await bookingService.getByUser();
      setBookings(data);
    } catch (err) {
      console.error('Failed to fetch bookings:', err);
    } finally {
      setLoading(false);
    }
  };

  const fetchAdminData = async () => {
    try {
      const [roomsData, usersData, allBkData, demandData] = await Promise.all([
        roomService.getAll(),
        adminService.getUsers(),
        adminService.getBookings(),
        adminService.getDemandAnalytics(),
      ]);
      setAdminRooms(Array.isArray(roomsData) ? roomsData : []);
      setAdminUsers(Array.isArray(usersData) ? usersData : []);
      setAdminBookings(Array.isArray(allBkData) ? allBkData : []);
      setDemandAnalytics(demandData);
    } catch (err) {
      setAdminMsg(err.message || 'Unable to load admin data');
    }
  };

  const handleRunAiSim = async () => {
    const payload = {
      room_type: simInput.room_type,
      base_price: Number(simInput.base_price),
      lead_time_days: Number(simInput.lead_time_days),
      stay_nights: 3,
      guests: 2,
      arrival_month: 12,
      is_weekend: true,
      occupancy_ratio: Number(simInput.occupancy_ratio),
      has_promo: false,
      previous_cancellations: Number(simInput.previous_cancellations),
    };
    const [pricing, risk] = await Promise.all([
      mlService.predictPricing(payload),
      mlService.predictCancellationRisk(payload),
    ]);
    setSimResult({ pricing, risk });
  };

  const handleCreateRoom = async (e) => {
    e.preventDefault();
    setAdminMsg('');
    try {
      await adminService.createRoom({
        ...newRoom,
        pricePerNight: Number(newRoom.pricePerNight),
        maxGuests: Number(newRoom.maxGuests),
        totalRooms: Number(newRoom.totalRooms),
        roomsLeft: Number(newRoom.roomsLeft),
        available: Number(newRoom.roomsLeft) > 0,
      });
      setAdminMsg('✅ Room added and synced to PostgreSQL & Swagger!');
      setNewRoom({ ...newRoom, name: '', location: '', description: '' });
      await fetchAdminData();
    } catch (err) {
      setAdminMsg(`❌ ${err.message}`);
    }
  };

  const handleSaveRoomEdit = async (e) => {
    e.preventDefault();
    if (!editingRoom) return;
    setAdminMsg('');
    try {
      await adminService.updateRoom(editingRoom.id, {
        ...editingRoom,
        pricePerNight: Number(editingRoom.pricePerNight),
        roomsLeft: Number(editingRoom.roomsLeft),
        available: Number(editingRoom.roomsLeft) > 0,
      });
      setAdminMsg(`✅ Room #${editingRoom.id} updated in PostgreSQL!`);
      setEditingRoom(null);
      await fetchAdminData();
    } catch (err) {
      setAdminMsg(`❌ ${err.message}`);
    }
  };

  const handleDeleteRoom = async (id) => {
    setAdminMsg('');
    try {
      await adminService.deleteRoom(id);
      setAdminMsg(`✅ Room #${id} deleted from PostgreSQL!`);
      await fetchAdminData();
    } catch (err) {
      setAdminMsg(`❌ ${err.message}`);
    }
  };

  const handleCancel = async (bookingId) => {
    setCancelling(true);
    try {
      await bookingService.cancel(bookingId);
      setBookings(prev =>
        prev.map(b => b.id === bookingId ? { ...b, status: 'CANCELLED' } : b)
      );
      setCancelModal(null);
      if (isAdmin) fetchAdminData();
    } catch (err) {
      console.error('Failed to cancel booking:', err);
    } finally {
      setCancelling(false);
    }
  };

  const formatPrice = (price) => {
    return new Intl.NumberFormat('en-IN', {
      style: 'currency',
      currency: 'INR',
      maximumFractionDigits: 0,
    }).format(price || 0);
  };

  const formatDate = (dateStr) => {
    if (!dateStr) return '—';
    return new Date(dateStr).toLocaleDateString('en-IN', {
      day: 'numeric',
      month: 'short',
      year: 'numeric',
    });
  };

  const getStatusBadge = (status) => {
    const styles = {
      CONFIRMED: 'bg-emerald-500/15 text-emerald-400 border-emerald-500/30',
      PENDING: 'bg-amber-500/15 text-amber-400 border-amber-500/30',
      COMPLETED: 'bg-blue-500/15 text-blue-400 border-blue-500/30',
      CANCELLED: 'bg-red-500/15 text-red-400 border-red-500/30',
    };
    return styles[status] || styles.PENDING;
  };

  const activeBookings = bookings.filter(b => ['CONFIRMED', 'PENDING'].includes(b.status));
  const pastBookings = bookings.filter(b => ['COMPLETED', 'CANCELLED'].includes(b.status));
  const displayBookings = activeTab === 'active' ? activeBookings : pastBookings;

  return (
    <div className="min-h-screen bg-navy-950" style={{ paddingTop: '8rem', paddingBottom: '5rem' }}>
      <div className="max-w-6xl mx-auto px-4 sm:px-6 lg:px-8">
        <div className="mb-10">
          <div className="flex items-center gap-4 mb-4">
            <div className="w-14 h-14 rounded-full bg-gradient-gold flex items-center justify-center shadow-gold">
              <span className="text-navy-950 font-bold text-xl" style={{ fontFamily: 'var(--font-heading)' }}>
                {user?.username?.charAt(0).toUpperCase()}
              </span>
            </div>
            <div>
              <h1
                className="text-2xl sm:text-3xl font-bold text-white"
                style={{ fontFamily: 'var(--font-heading)' }}
              >
                Welcome back, <span className="text-gradient-gold">{user?.username}</span>
              </h1>
              <p className="text-white/40 text-sm">
                {user?.email} · Role: <span className="text-gold-300 font-semibold">{user?.role}</span>
              </p>
            </div>
          </div>
        </div>

        {/* Stats Cards */}
        <div className="grid grid-cols-2 sm:grid-cols-4 gap-4 mb-10">
          {[
            { label: 'Total Bookings', value: bookings.length, icon: '📋' },
            { label: 'Active', value: activeBookings.length, icon: '✅' },
            { label: 'Completed', value: bookings.filter(b => b.status === 'COMPLETED').length, icon: '🏆' },
            { label: 'Cancelled', value: bookings.filter(b => b.status === 'CANCELLED').length, icon: '❌' },
          ].map((stat) => (
            <div key={stat.label} className="glass-dark rounded-xl p-4 text-center">
              <p className="text-2xl mb-1">{stat.icon}</p>
              <p className="text-2xl font-bold text-white" style={{ fontFamily: 'var(--font-heading)' }}>
                {stat.value}
              </p>
              <p className="text-white/40 text-xs">{stat.label}</p>
            </div>
          ))}
        </div>

        {/* Tabs */}
        <div className="flex flex-wrap gap-2 mb-8">
          <button
            onClick={() => setActiveTab('active')}
            className={`px-6 py-3 rounded-xl text-sm font-semibold transition-all duration-300 ${
              activeTab === 'active'
                ? 'bg-gradient-gold text-navy-950 shadow-gold'
                : 'glass text-white/60 hover:text-white'
            }`}
          >
            Active Reservations
            {activeBookings.length > 0 && (
              <span className={`ml-2 px-2 py-0.5 rounded-full text-xs ${
                activeTab === 'active'
                  ? 'bg-navy-950/20 text-navy-950'
                  : 'bg-gold-400/20 text-gold-400'
              }`}>
                {activeBookings.length}
              </span>
            )}
          </button>
          <button
            onClick={() => setActiveTab('past')}
            className={`px-6 py-3 rounded-xl text-sm font-semibold transition-all duration-300 ${
              activeTab === 'past'
                ? 'bg-gradient-gold text-navy-950 shadow-gold'
                : 'glass text-white/60 hover:text-white'
            }`}
          >
            Past Reservations
            {pastBookings.length > 0 && (
              <span className={`ml-2 px-2 py-0.5 rounded-full text-xs ${
                activeTab === 'past'
                  ? 'bg-navy-950/20 text-navy-950'
                  : 'bg-white/20 text-white/60'
              }`}>
                {pastBookings.length}
              </span>
            )}
          </button>
          {isAdmin && (
            <button
              onClick={() => { setActiveTab('admin'); fetchAdminData(); }}
              className={`px-6 py-3 rounded-xl text-sm font-semibold transition-all duration-300 ${
                activeTab === 'admin'
                  ? 'bg-gradient-gold text-navy-950 shadow-gold'
                  : 'glass text-gold-300 hover:text-white border border-gold-400/30'
              }`}
            >
              Admin Console ({adminRooms.length} Rooms)
            </button>
          )}
        </div>

        {/* ADMIN CONSOLE TAB */}
        {activeTab === 'admin' && isAdmin ? (
          <div className="space-y-8">
            {adminMsg && (
              <div className="p-3 rounded-xl bg-white/5 border border-gold-400/30 text-sm text-white">
                {adminMsg}
              </div>
            )}

            {/* Add New Room Form */}
            <form onSubmit={handleCreateRoom} className="glass-dark rounded-2xl p-6 space-y-4">
              <div className="flex items-center justify-between">
                <h2 className="text-lg font-bold text-white">Add New Property (Syncs to DB, Website &amp; Swagger)</h2>
                <button type="button" onClick={fetchAdminData} className="text-xs text-gold-400 hover:underline">
                  Refresh Live DB
                </button>
              </div>
              <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
                <input
                  required
                  placeholder="Room Name"
                  value={newRoom.name}
                  onChange={(e) => setNewRoom({ ...newRoom, name: e.target.value })}
                  className="px-4 py-2.5 rounded-xl bg-white/5 border border-white/10 text-white text-sm"
                />
                <select
                  value={newRoom.type}
                  onChange={(e) => setNewRoom({ ...newRoom, type: e.target.value })}
                  className="px-4 py-2.5 rounded-xl bg-white/5 border border-white/10 text-white text-sm"
                >
                  <option value="DELUXE" className="bg-navy-900">DELUXE</option>
                  <option value="SUITE" className="bg-navy-900">SUITE</option>
                  <option value="VILLA" className="bg-navy-900">VILLA</option>
                  <option value="PENTHOUSE" className="bg-navy-900">PENTHOUSE</option>
                </select>
                <input
                  required
                  placeholder="Location (e.g. Goa)"
                  value={newRoom.location}
                  onChange={(e) => setNewRoom({ ...newRoom, location: e.target.value })}
                  className="px-4 py-2.5 rounded-xl bg-white/5 border border-white/10 text-white text-sm"
                />
                <input
                  type="number"
                  required
                  placeholder="Price / night"
                  value={newRoom.pricePerNight}
                  onChange={(e) => setNewRoom({ ...newRoom, pricePerNight: e.target.value })}
                  className="px-4 py-2.5 rounded-xl bg-white/5 border border-white/10 text-white text-sm"
                />
                <input
                  type="number"
                  required
                  placeholder="Rooms Left"
                  value={newRoom.roomsLeft}
                  onChange={(e) => setNewRoom({ ...newRoom, roomsLeft: e.target.value })}
                  className="px-4 py-2.5 rounded-xl bg-white/5 border border-white/10 text-white text-sm"
                />
                <input
                  placeholder="Image URL"
                  value={newRoom.image}
                  onChange={(e) => setNewRoom({ ...newRoom, image: e.target.value })}
                  className="px-4 py-2.5 rounded-xl bg-white/5 border border-white/10 text-white text-sm"
                />
              </div>
              <input
                placeholder="Description"
                value={newRoom.description}
                onChange={(e) => setNewRoom({ ...newRoom, description: e.target.value })}
                className="w-full px-4 py-2.5 rounded-xl bg-white/5 border border-white/10 text-white text-sm"
              />
              <button type="submit" className="btn-gold !py-2.5 !px-6 text-sm">
                Create Room in DB
              </button>
            </form>

            {/* Manage Rooms */}
            <div className="glass-dark rounded-2xl p-6 space-y-4">
              <h2 className="text-lg font-bold text-white">Live Room Inventory ({adminRooms.length})</h2>
              <div className="space-y-3">
                {adminRooms.map((r) => (
                  <div key={r.id} className="p-4 rounded-xl bg-white/5 border border-white/10 flex flex-col sm:flex-row sm:items-center justify-between gap-3">
                    <div>
                      <p className="text-white font-semibold">
                        #{r.id} · {r.name} <span className="text-xs text-gold-400">({r.type} · {r.location})</span>
                      </p>
                      <p className="text-xs text-white/50">
                        {formatPrice(r.pricePerNight)}/night · Left: {r.roomsLeft >= 100000 ? 'Unlimited' : r.roomsLeft} · Rating: {r.rating} ({r.reviewCount})
                      </p>
                    </div>
                    <div className="flex gap-2">
                      <button
                        onClick={() => setEditingRoom({ ...r })}
                        className="px-3 py-1.5 rounded-lg bg-white/10 text-white text-xs hover:bg-white/20"
                      >
                        Edit (PUT)
                      </button>
                      <button
                        onClick={() => handleDeleteRoom(r.id)}
                        className="px-3 py-1.5 rounded-lg bg-red-500/15 text-red-400 text-xs hover:bg-red-500/25"
                      >
                        Delete
                      </button>
                    </div>
                  </div>
                ))}
              </div>
            </div>

            {/* AI Demand & Cancellation Risk Panel */}
            <div className="glass-dark rounded-2xl p-6 space-y-4 border border-gold-400/20">
              <div className="flex items-center justify-between flex-wrap gap-2">
                <div>
                  <p className="text-gold-400 text-xs font-semibold uppercase tracking-wider">ONNX CPU ML + Redis Streams</p>
                  <h2 className="text-lg font-bold text-white">Demand &amp; Cancellation Risk Intelligence</h2>
                </div>
                <button type="button" onClick={handleRunAiSim} className="btn-gold !py-2 !px-4 text-xs">
                  Run Live ML Forecast
                </button>
              </div>

              {demandAnalytics && (
                <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 text-center">
                  <div className="p-3 rounded-xl bg-white/5">
                    <p className="text-lg font-bold text-white">{demandAnalytics.totalBookings ?? 0}</p>
                    <p className="text-[11px] text-white/40">Stream Bookings</p>
                  </div>
                  <div className="p-3 rounded-xl bg-white/5">
                    <p className="text-lg font-bold text-amber-300">{demandAnalytics.totalCancellations ?? 0}</p>
                    <p className="text-[11px] text-white/40">Stream Cancellations</p>
                  </div>
                  <div className="p-3 rounded-xl bg-white/5">
                    <p className="text-lg font-bold text-emerald-400">
                      {Math.round((demandAnalytics.overallCancellationRate || 0) * 100)}%
                    </p>
                    <p className="text-[11px] text-white/40">Cancellation Rate</p>
                  </div>
                  <div className="p-3 rounded-xl bg-white/5">
                    <p className="text-lg font-bold text-gold-400">{formatPrice(demandAnalytics.grossRevenue || 0)}</p>
                    <p className="text-[11px] text-white/40">Event Gross Revenue</p>
                  </div>
                </div>
              )}

              <div className="grid grid-cols-2 sm:grid-cols-5 gap-2 text-xs">
                <select
                  value={simInput.room_type}
                  onChange={(e) => setSimInput({ ...simInput, room_type: e.target.value })}
                  className="px-3 py-2 rounded-lg bg-white/5 border border-white/10 text-white"
                >
                  <option value="DELUXE" className="bg-navy-900">DELUXE</option>
                  <option value="SUITE" className="bg-navy-900">SUITE</option>
                  <option value="VILLA" className="bg-navy-900">VILLA</option>
                  <option value="PENTHOUSE" className="bg-navy-900">PENTHOUSE</option>
                </select>
                <input
                  type="number"
                  placeholder="Base INR"
                  value={simInput.base_price}
                  onChange={(e) => setSimInput({ ...simInput, base_price: e.target.value })}
                  className="px-3 py-2 rounded-lg bg-white/5 border border-white/10 text-white"
                />
                <input
                  type="number"
                  placeholder="Lead Days"
                  value={simInput.lead_time_days}
                  onChange={(e) => setSimInput({ ...simInput, lead_time_days: e.target.value })}
                  className="px-3 py-2 rounded-lg bg-white/5 border border-white/10 text-white"
                />
                <input
                  type="number"
                  step="0.05"
                  min="0"
                  max="1"
                  placeholder="Occupancy (0-1)"
                  value={simInput.occupancy_ratio}
                  onChange={(e) => setSimInput({ ...simInput, occupancy_ratio: e.target.value })}
                  className="px-3 py-2 rounded-lg bg-white/5 border border-white/10 text-white"
                />
                <input
                  type="number"
                  min="0"
                  placeholder="Prev Cancels"
                  value={simInput.previous_cancellations}
                  onChange={(e) => setSimInput({ ...simInput, previous_cancellations: e.target.value })}
                  className="px-3 py-2 rounded-lg bg-white/5 border border-white/10 text-white"
                />
              </div>

              {simResult && (
                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 text-xs">
                  <div className="p-3 rounded-xl bg-white/5 border border-white/10">
                    <p className="text-white/50">Dynamic Pricing Forecast</p>
                    {simResult.pricing ? (
                      <p className="text-gold-300 font-semibold mt-1">
                        {formatPrice(simResult.pricing.final_price)} ({simResult.pricing.multiplier}x · {simResult.pricing.reason_tag})
                      </p>
                    ) : (
                      <p className="text-white/40 mt-1">ML service offline — base rate fallback active</p>
                    )}
                  </div>
                  <div className="p-3 rounded-xl bg-white/5 border border-white/10">
                    <p className="text-white/50">Cancellation Risk Prediction</p>
                    {simResult.risk ? (
                      <p className={`font-semibold mt-1 ${
                        simResult.risk.risk_tier === 'HIGH' ? 'text-red-400'
                          : simResult.risk.risk_tier === 'MEDIUM' ? 'text-amber-300' : 'text-emerald-400'
                      }`}>
                        {simResult.risk.risk_score_pct}% ({simResult.risk.risk_tier} RISK)
                      </p>
                    ) : (
                      <p className="text-white/40 mt-1">ML service offline — risk check degraded</p>
                    )}
                  </div>
                </div>
              )}
            </div>

            {/* All Bookings & Users Summary */}
            <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
              <div className="glass-dark rounded-2xl p-6 space-y-3">
                <h3 className="text-base font-bold text-white">All Bookings ({adminBookings.length})</h3>
                <div className="max-h-64 overflow-y-auto space-y-2 text-xs">
                  {adminBookings.map((b) => (
                    <div key={b.id} className="p-2.5 rounded-lg bg-white/5 flex justify-between items-center gap-2">
                      <div>
                        <span className="text-white font-medium">{b.userId}</span> · {b.roomName}
                        <p className="text-white/40">
                          {b.bookingId} · {b.status}
                          {b.cancellationRiskTier && b.cancellationRiskTier !== 'UNAVAILABLE' && (
                            <span className={`ml-2 px-1.5 py-0.5 rounded text-[10px] font-semibold ${
                              b.cancellationRiskTier === 'HIGH' ? 'bg-red-500/20 text-red-300'
                                : b.cancellationRiskTier === 'MEDIUM' ? 'bg-amber-500/20 text-amber-300'
                                  : 'bg-emerald-500/20 text-emerald-300'
                            }`}>
                              Risk: {b.cancellationRiskTier}{b.cancellationRiskScore != null ? ` (${b.cancellationRiskScore}%)` : ''}
                            </span>
                          )}
                        </p>
                      </div>
                      <span className="text-gold-400 font-semibold">{formatPrice(b.totalPrice)}</span>
                    </div>
                  ))}
                </div>
              </div>

              <div className="glass-dark rounded-2xl p-6 space-y-3">
                <h3 className="text-base font-bold text-white">Registered Users ({adminUsers.length})</h3>
                <div className="max-h-64 overflow-y-auto space-y-2 text-xs">
                  {adminUsers.map((u) => (
                    <div key={u.id} className="p-2.5 rounded-lg bg-white/5 flex justify-between items-center">
                      <div>
                        <span className="text-white font-medium">{u.username}</span>
                        <p className="text-white/40">{u.email}</p>
                      </div>
                      <span className="px-2 py-0.5 rounded bg-gold-400/20 text-gold-300 font-mono">{u.role}</span>
                    </div>
                  ))}
                </div>
              </div>
            </div>
          </div>
        ) : (
          /* USER BOOKINGS LIST */
          loading ? (
            <div className="space-y-4">
              {[...Array(3)].map((_, i) => (
                <div key={i} className="glass-dark rounded-2xl p-6 animate-pulse">
                  <div className="flex gap-4">
                    <div className="w-28 h-20 rounded-lg bg-navy-700/50" />
                    <div className="flex-1 space-y-2">
                      <div className="h-4 bg-navy-700/50 rounded w-1/4" />
                      <div className="h-5 bg-navy-700/50 rounded w-1/2" />
                      <div className="h-3 bg-navy-700/50 rounded w-1/3" />
                    </div>
                  </div>
                </div>
              ))}
            </div>
          ) : displayBookings.length === 0 ? (
            <div className="text-center py-20">
              <h3 className="text-xl text-white font-semibold mb-2" style={{ fontFamily: 'var(--font-heading)' }}>
                {activeTab === 'active' ? 'No Active Reservations' : 'No Past Reservations'}
              </h3>
              <p className="text-white/40 text-sm mb-6">
                {activeTab === 'active'
                  ? 'Start exploring our luxury properties and book your dream stay!'
                  : 'Your past reservations will appear here.'}
              </p>
              {activeTab === 'active' && (
                <button onClick={() => navigate('/search')} className="btn-gold">
                  Explore Properties
                </button>
              )}
            </div>
          ) : (
            <div className="space-y-4">
              {displayBookings.map((booking, index) => (
                <div
                  key={booking.id}
                  className="glass-dark rounded-2xl overflow-hidden hover:bg-white/[0.03] transition-all duration-300 animate-fade-in-up"
                  style={{ animationDelay: `${index * 0.08}s`, opacity: 0 }}
                >
                  <div className="flex flex-col sm:flex-row">
                    <div className="sm:w-44 h-40 sm:h-auto relative overflow-hidden">
                      <img
                        src={booking.image || '/images/room-deluxe.jpg'}
                        alt={booking.roomName}
                        onError={(e) => {
                          e.currentTarget.onerror = null;
                          e.currentTarget.src = '/images/room-villa.jpg';
                        }}
                        className="w-full h-full object-cover"
                      />
                      <div className="absolute inset-0 bg-gradient-to-r from-transparent to-navy-950/50 hidden sm:block" />
                    </div>

                    <div className="flex-1 p-5 sm:p-6">
                      <div className="flex flex-col sm:flex-row sm:items-start justify-between gap-4">
                        <div className="flex-1">
                          <div className="flex items-center gap-3 flex-wrap mb-1">
                            <span className="text-gold-400 text-xs font-semibold uppercase tracking-wider">
                              {booking.roomType}
                            </span>
                            <span className={`px-2.5 py-0.5 rounded-full text-xs font-semibold border ${getStatusBadge(booking.status)}`}>
                              {booking.status}
                            </span>
                            {booking.promoCode && (
                              <span className="px-2 py-0.5 rounded-full text-[11px] bg-gold-400/15 text-gold-300 border border-gold-400/30 font-mono">
                                {booking.promoCode} (-{formatPrice(booking.discountAmount)})
                              </span>
                            )}
                          </div>
                          <h3
                            className="text-lg font-semibold text-white mb-2"
                            style={{ fontFamily: 'var(--font-heading)' }}
                          >
                            {booking.roomName}
                          </h3>

                          <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 text-sm">
                            <div>
                              <p className="text-white/30 text-xs mb-0.5">Booking ID</p>
                              <p className="text-white/70 font-medium font-mono text-xs">{booking.bookingId || booking.id}</p>
                            </div>
                            <div>
                              <p className="text-white/30 text-xs mb-0.5">Check-in</p>
                              <p className="text-white/70 font-medium">{formatDate(booking.checkIn)}</p>
                            </div>
                            <div>
                              <p className="text-white/30 text-xs mb-0.5">Check-out</p>
                              <p className="text-white/70 font-medium">{formatDate(booking.checkOut)}</p>
                            </div>
                            <div>
                              <p className="text-white/30 text-xs mb-0.5">Guests</p>
                              <p className="text-white/70 font-medium">{booking.guests}</p>
                            </div>
                          </div>
                        </div>

                        <div className="sm:text-right flex sm:flex-col items-center sm:items-end justify-between sm:justify-start gap-2 pt-2 sm:pt-0 border-t sm:border-t-0 border-white/5 sm:ml-4">
                          <div>
                            <p className="text-white/30 text-xs mb-0.5">Total</p>
                            <p className="text-gold-400 font-bold text-lg" style={{ fontFamily: 'var(--font-heading)' }}>
                              {formatPrice(booking.totalPrice)}
                            </p>
                          </div>

                          <div className="flex flex-wrap gap-2 justify-end">
                            <button
                              onClick={() => setReceiptModal(booking)}
                              className="px-3 py-1.5 rounded-lg bg-white/5 text-white/80 text-xs font-medium hover:bg-white/10 border border-white/10 transition-all"
                            >
                              Receipt
                            </button>
                            {booking.status !== 'CANCELLED' && booking.roomId && (
                              <button
                                onClick={() => setReviewRoom({
                                  id: booking.roomId,
                                  name: booking.roomName,
                                  location: booking.location,
                                  rating: 4.8,
                                })}
                                className="px-3 py-1.5 rounded-lg bg-gold-400/10 text-gold-300 text-xs font-medium hover:bg-gold-400/20 border border-gold-400/30 transition-all"
                              >
                                Write Review
                              </button>
                            )}
                            {booking.status === 'CONFIRMED' && (
                              <button
                                onClick={() => setCancelModal(booking)}
                                className="px-3 py-1.5 rounded-lg bg-red-500/10 text-red-400 text-xs font-medium hover:bg-red-500/20 border border-red-500/20 transition-all"
                              >
                                Cancel
                              </button>
                            )}
                          </div>
                        </div>
                      </div>
                    </div>
                  </div>
                </div>
              ))}
            </div>
          )
        )}
      </div>

      {/* Edit Room Modal (Admin PUT) */}
      {editingRoom && (
        <div className="fixed inset-0 z-[100] flex items-center justify-center p-4" onClick={() => setEditingRoom(null)}>
          <div className="absolute inset-0 bg-navy-950/80 backdrop-blur-sm" />
          <form
            onSubmit={handleSaveRoomEdit}
            onClick={(e) => e.stopPropagation()}
            className="relative w-full max-w-md glass-dark rounded-3xl p-6 space-y-4"
          >
            <h3 className="text-lg font-bold text-white">Edit Room #{editingRoom.id}</h3>
            <input
              value={editingRoom.name}
              onChange={(e) => setEditingRoom({ ...editingRoom, name: e.target.value })}
              className="w-full px-4 py-2.5 rounded-xl bg-white/5 border border-white/10 text-white text-sm"
            />
            <div className="grid grid-cols-2 gap-3">
              <div>
                <label className="text-xs text-white/50">Price / night</label>
                <input
                  type="number"
                  value={editingRoom.pricePerNight}
                  onChange={(e) => setEditingRoom({ ...editingRoom, pricePerNight: e.target.value })}
                  className="w-full px-4 py-2.5 rounded-xl bg-white/5 border border-white/10 text-white text-sm"
                />
              </div>
              <div>
                <label className="text-xs text-white/50">Rooms Left</label>
                <input
                  type="number"
                  value={editingRoom.roomsLeft}
                  onChange={(e) => setEditingRoom({ ...editingRoom, roomsLeft: e.target.value })}
                  className="w-full px-4 py-2.5 rounded-xl bg-white/5 border border-white/10 text-white text-sm"
                />
              </div>
            </div>
            <div className="flex gap-3">
              <button type="submit" className="btn-gold flex-1 !py-2.5 text-sm">Save Update</button>
              <button type="button" onClick={() => setEditingRoom(null)} className="flex-1 py-2.5 rounded-xl glass text-white text-sm">Cancel</button>
            </div>
          </form>
        </div>
      )}

      {/* Receipt / Invoice Modal */}
      {receiptModal && (
        <div
          className="fixed inset-0 z-[100] flex items-center justify-center p-4"
          onClick={() => setReceiptModal(null)}
        >
          <div className="absolute inset-0 bg-navy-950/80 backdrop-blur-sm animate-fade-in" />
          <div
            className="relative w-full max-w-md glass-dark rounded-3xl shadow-modal overflow-hidden animate-scale-in"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="h-2 bg-gradient-gold" />
            <div className="p-7 space-y-4">
              <div className="flex items-start justify-between">
                <div>
                  <p className="text-gold-400 text-xs font-semibold uppercase tracking-wider">Starlight Stays Invoice</p>
                  <h3 className="text-xl font-bold text-white mt-1" style={{ fontFamily: 'var(--font-heading)' }}>
                    {receiptModal.roomName}
                  </h3>
                  <p className="text-white/50 text-xs">{receiptModal.location} · {receiptModal.roomType}</p>
                </div>
                <button onClick={() => setReceiptModal(null)} className="text-white/40 hover:text-white">✕</button>
              </div>

              <div className="p-4 rounded-xl bg-white/5 border border-white/10 space-y-2 text-sm">
                <div className="flex justify-between">
                  <span className="text-white/50">Booking Reference</span>
                  <span className="text-white font-mono text-xs">{receiptModal.bookingId || receiptModal.id}</span>
                </div>
                <div className="flex justify-between">
                  <span className="text-white/50">Guest</span>
                  <span className="text-white">{receiptModal.userId || user?.username}</span>
                </div>
                <div className="flex justify-between">
                  <span className="text-white/50">Dates</span>
                  <span className="text-white">{formatDate(receiptModal.checkIn)} → {formatDate(receiptModal.checkOut)}</span>
                </div>
                <div className="flex justify-between">
                  <span className="text-white/50">Guests</span>
                  <span className="text-white">{receiptModal.guests}</span>
                </div>
                <div className="flex justify-between">
                  <span className="text-white/50">Status</span>
                  <span className="text-emerald-400 font-semibold">{receiptModal.status}</span>
                </div>
                {receiptModal.promoCode && (
                  <div className="flex justify-between text-emerald-400">
                    <span>Promo ({receiptModal.promoCode})</span>
                    <span>-{formatPrice(receiptModal.discountAmount)}</span>
                  </div>
                )}
                <div className="border-t border-white/10 pt-2 flex justify-between font-bold text-base">
                  <span className="text-white">Total Amount</span>
                  <span className="text-gold-400">{formatPrice(receiptModal.totalPrice)}</span>
                </div>
              </div>

              <div className="flex gap-3">
                <button onClick={() => window.print()} className="btn-gold flex-1 !py-2.5 text-sm">
                  Print / Save PDF
                </button>
                <button onClick={() => setReceiptModal(null)} className="flex-1 py-2.5 rounded-xl glass text-white text-sm font-medium hover:bg-white/10">
                  Close
                </button>
              </div>
            </div>
          </div>
        </div>
      )}

      {/* Cancel Confirmation Modal */}
      {cancelModal && (
        <div
          className="fixed inset-0 z-[100] flex items-center justify-center p-4"
          onClick={() => !cancelling && setCancelModal(null)}
        >
          <div className="absolute inset-0 bg-navy-950/80 backdrop-blur-sm animate-fade-in" />
          <div
            className="relative w-full max-w-md glass-dark rounded-3xl shadow-modal overflow-hidden animate-scale-in"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="h-2 bg-gradient-to-r from-red-500 to-red-600" />
            <div className="p-8 text-center">
              <h3 className="text-xl font-semibold text-white mb-2" style={{ fontFamily: 'var(--font-heading)' }}>
                Cancel Reservation?
              </h3>
              <p className="text-white/50 text-sm mb-2">
                Are you sure you want to cancel your reservation at
              </p>
              <p className="text-white font-medium mb-6">{cancelModal.roomName}?</p>

              <div className="flex gap-3">
                <button
                  onClick={() => setCancelModal(null)}
                  disabled={cancelling}
                  className="flex-1 py-3 rounded-xl glass text-white text-sm font-medium hover:bg-white/10 transition-all"
                >
                  Keep Reservation
                </button>
                <button
                  onClick={() => handleCancel(cancelModal.id)}
                  disabled={cancelling}
                  className="flex-1 py-3 rounded-xl bg-red-500 text-white text-sm font-semibold hover:bg-red-600 transition-all"
                >
                  {cancelling ? 'Cancelling...' : 'Yes, Cancel'}
                </button>
              </div>
            </div>
          </div>
        </div>
      )}

      <RoomReviewsModal
        isOpen={!!reviewRoom}
        onClose={() => setReviewRoom(null)}
        room={reviewRoom}
      />
    </div>
  );
}
