import { useState, useEffect } from 'react';
import { errorMessage, notifyError, notifySuccess, notifyWarning } from '../lib/errors';
import { financialAPI, restaurantAPI } from '../services/api';
import { useAuthStore } from '../store/authStore';
import { getCurrentRestaurantId } from '../utils/restaurant';
import { usePagedList } from '../hooks/usePagedList';
import TablePagination from '../components/TablePagination';
import { useTranslation } from 'react-i18next';
import { format, startOfMonth } from 'date-fns';
import { Plus, Trash2, Check, Link as LinkIcon } from 'lucide-react';
import { Link, useSearchParams } from 'react-router-dom';

// What an expense can be filed under when it is entered here.
const CATEGORIES = [
  'RENT', 'UTILITIES', 'SUPPLIES', 'INVENTORY', 'MARKETING', 'INSURANCE', 'MAINTENANCE', 'EQUIPMENT',
  'LICENSES', 'TAXES', 'DELIVERY_COSTS', 'PROFESSIONAL_FEES', 'BANK_FEES', 'OTHER',
];
// What the list can be narrowed to: those, plus two kinds of row nobody enters on this screen —
// cost-of-goods entries, and paid salaries, which come from the payroll screen. Offering "Payroll"
// in the new-expense form as well only produced an expense the server refuses.
const FILTER_CATEGORIES = [...CATEGORIES, 'COST_OF_GOODS_SOLD', 'PAYROLL'];
const STATUSES = ['UNPAID', 'PAID', 'OVERDUE'];
const PAYMENT_METHODS = ['CASH', 'CARD', 'BANK_TRANSFER', 'CHECK', 'OTHER'];

// The filters at rest: this month so far, nothing else narrowed. An empty value means "do not filter
// on this". The dates are the reader's own calendar days; read off the UTC clock, the first of the
// month comes out as the last day of the month before for anyone east of Greenwich.
const monthToDate = () => {
  const today = new Date();
  return {
    category: '',
    status: '',
    paymentMethod: '',
    approved: '',
    startDate: format(startOfMonth(today), 'yyyy-MM-dd'),
    endDate: format(today, 'yyyy-MM-dd'),
  };
};

const FILTER_CONTROL =
  'px-4 py-2 border border-gray-300 rounded-lg focus:ring-2 focus:ring-blue-500 focus:border-transparent';

const money = (amount) => Number(amount ?? 0).toFixed(2);

const Expenses = () => {
  const { t } = useTranslation();
  const { user } = useAuthStore();
  const [searchParams] = useSearchParams();
  const [restaurants, setRestaurants] = useState([]);
  // The signed-in user's own restaurant, not restaurant 1: asking for somebody else's is refused.
  const [selectedRestaurant, setSelectedRestaurant] = useState(() => getCurrentRestaurantId());
  const [saving, setSaving] = useState(false);
  const [showModal, setShowModal] = useState(false);
  const [showPaymentModal, setShowPaymentModal] = useState(false);
  const [selectedExpense, setSelectedExpense] = useState(null);

  // The server filters and pages the list — expenses and paid salaries together — and totals
  // everything the filters match. A link from the purchase orders screen arrives as
  // ?search=<expense number>; that expense can be from any month, so the dates are left open.
  const linkedSearch = searchParams.get('search');
  const list = usePagedList(
    (query) =>
      selectedRestaurant
        ? financialAPI.searchExpenses(selectedRestaurant, query).then((res) => res.data.data)
        : null,
    {
      filters: monthToDate(),
      initial: linkedSearch ? { search: linkedSearch, startDate: '', endDate: '' } : {},
      deps: [selectedRestaurant],
    },
  );

  const [formData, setFormData] = useState({
    restaurantId: getCurrentRestaurantId() || '',
    expenseDate: new Date().toISOString().split('T')[0],
    category: 'SUPPLIES',
    description: '',
    vendor: '',
    amount: 0,
    taxAmount: 0,
    paymentMethod: 'BANK_TRANSFER',
    referenceNumber: '',
    notes: '',
    recurring: false,
    recurringPeriod: null,
    paidFromShiftDrawer: false,
  });

  useEffect(() => {
    loadRestaurants();
  }, []);

  useEffect(() => {
    if (user?.restaurantId && !selectedRestaurant) {
      setSelectedRestaurant(user.restaurantId);
      setFormData(prev => ({ ...prev, restaurantId: user.restaurantId }));
    }
  }, [user]);

  const loadRestaurants = async () => {
    try {
      const response = await restaurantAPI.getAll({ page: 0, size: 100 });
      // Handle both paginated and non-paginated responses
      const restaurantsData = response.data.data?.content || response.data.data || [];
      setRestaurants(Array.isArray(restaurantsData) ? restaurantsData : []);

      // Set first restaurant as default if none selected
      if (!selectedRestaurant && restaurantsData.length > 0 && !user?.restaurantId) {
        const firstRestaurantId = restaurantsData[0].id;
        setSelectedRestaurant(firstRestaurantId);
        setFormData(prev => ({ ...prev, restaurantId: firstRestaurantId }));
      }
    } catch (error) {
      console.error('Failed to load restaurants:', error);
      setRestaurants([]);
    }
  };

  // Another restaurant's expenses start from its first page.
  const changeRestaurant = (restaurantId) => {
    setSelectedRestaurant(restaurantId);
    setFormData(prev => ({ ...prev, restaurantId }));
    list.setPage(0);
  };

  const handleSave = async () => {
    try {
      if (!formData.description || !formData.amount) {
        notifyWarning(t('finance.common.fillRequiredFields'));
        return;
      }

      setSaving(true);
      await financialAPI.createExpense(formData);
      notifySuccess(t('finance.expenses.messages.createSuccess'));
      setShowModal(false);
      resetForm();
      list.reloadFromTop();
    } catch (error) {
      console.error('Failed to create expense:', error);
      notifyError(error);
    } finally {
      setSaving(false);
    }
  };

  const handleApprove = async (id) => {
    try {
      await financialAPI.approveExpense(id, user?.username || 'ADMIN');
      notifySuccess(t('finance.expenses.messages.approveSuccess'));
      list.reload();
    } catch (error) {
      console.error('Failed to approve expense:', error);
      notifyError(error);
    }
  };

  const handleRecordPayment = async () => {
    try {
      setSaving(true);
      const paymentDate = new Date().toISOString().split('T')[0];
      const recordedBy = user?.username || 'ADMIN';
      await financialAPI.recordExpensePayment(selectedExpense.id, paymentDate, recordedBy);
      notifySuccess(t('finance.expenses.messages.paymentSuccess'));
      setShowPaymentModal(false);
      setSelectedExpense(null);
      list.reload();
    } catch (error) {
      console.error('Failed to record payment:', error);
      notifyError(error);
    } finally {
      setSaving(false);
    }
  };

  const handleDelete = async (id) => {
    if (!window.confirm(t('finance.expenses.messages.confirmDelete'))) {
      return;
    }

    try {
      await financialAPI.deleteExpense(id);
      notifySuccess(t('finance.expenses.messages.deleteSuccess'));
      list.reload();
    } catch (error) {
      console.error('Failed to delete expense:', error);
      notifyError(error);
    }
  };

  const resetForm = () => {
    setFormData({
      restaurantId: selectedRestaurant,
      expenseDate: new Date().toISOString().split('T')[0],
      category: 'SUPPLIES',
      description: '',
      vendor: '',
      amount: 0,
      taxAmount: 0,
      paymentMethod: 'BANK_TRANSFER',
      referenceNumber: '',
      notes: '',
      recurring: false,
      recurringPeriod: null,
      paidFromShiftDrawer: false,
    });
  };

  const getStatusBadge = (status) => {
    const statusColors = {
      UNPAID: 'bg-red-100 text-red-800',
      PAID: 'bg-green-100 text-green-800',
      PARTIALLY_PAID: 'bg-yellow-100 text-yellow-800',
      OVERDUE: 'bg-red-200 text-red-900'
    };
    return <span className={`px-2 py-1 rounded-full text-xs font-medium ${statusColors[status] || 'bg-gray-100 text-gray-800'}`}>
      {status?.replace(/_/g, ' ')}
    </span>;
  };

  const getCategoryBadge = (category) => {
    const categoryColors = {
      RENT: 'bg-purple-100 text-purple-800',
      UTILITIES: 'bg-blue-100 text-blue-800',
      SUPPLIES: 'bg-green-100 text-green-800',
      INVENTORY: 'bg-emerald-100 text-emerald-800',
      MARKETING: 'bg-pink-100 text-pink-800',
      INSURANCE: 'bg-indigo-100 text-indigo-800',
      MAINTENANCE: 'bg-orange-100 text-orange-800',
      EQUIPMENT: 'bg-teal-100 text-teal-800',
      LICENSES: 'bg-cyan-100 text-cyan-800',
      TAXES: 'bg-red-100 text-red-800',
      DELIVERY_COSTS: 'bg-yellow-100 text-yellow-800',
      PROFESSIONAL_FEES: 'bg-gray-100 text-gray-800',
      BANK_FEES: 'bg-slate-100 text-slate-800',
      PAYROLL: 'bg-violet-100 text-violet-800',
      OTHER: 'bg-gray-100 text-gray-800'
    };
    return <span className={`px-2 py-1 rounded-full text-xs font-medium ${categoryColors[category] || 'bg-gray-100 text-gray-800'}`}>
      {category?.replace(/_/g, ' ')}
    </span>;
  };

  return (
    <div className="p-6">
      <div className="flex justify-between items-center mb-6">
        <h1 className="text-2xl font-bold">{t('finance.expenses.title')}</h1>
        <button
          onClick={() => {
            setFormData(prev => ({
              ...prev,
              restaurantId: selectedRestaurant || getCurrentRestaurantId() || prev.restaurantId,
            }));
            setShowModal(true);
          }}
          className="flex items-center gap-2 px-4 py-2 bg-blue-600 text-white rounded-lg hover:bg-blue-700"
        >
          <Plus size={20} />
          {t('finance.expenses.createNew')}
        </button>
      </div>

      {/* Summary Cards — everything the filters match, not only the page on screen */}
      <div className="grid grid-cols-3 gap-4 mb-6">
        <div className="bg-white p-4 rounded-lg shadow">
          <div className="text-sm text-gray-600 mb-1">{t('finance.expenses.totalExpenses')}</div>
          <div className="text-2xl font-bold text-gray-900" data-testid="total-expenses">{money(list.result?.totalAmount)}</div>
        </div>
        <div className="bg-white p-4 rounded-lg shadow">
          <div className="text-sm text-gray-600 mb-1">{t('finance.expenses.unpaidExpenses')}</div>
          <div className="text-2xl font-bold text-red-600" data-testid="unpaid-expenses">{money(list.result?.unpaidAmount)}</div>
        </div>
        <div className="bg-white p-4 rounded-lg shadow">
          <div className="text-sm text-gray-600 mb-1">{t('finance.expenses.totalItems')}</div>
          <div className="text-2xl font-bold text-gray-900" data-testid="total-items">{list.total}</div>
        </div>
      </div>

      {/* Filters */}
      <div className="mb-4 flex flex-wrap items-center gap-4">
        <select
          value={selectedRestaurant || ''}
          onChange={(e) => changeRestaurant(e.target.value ? parseInt(e.target.value) : null)}
          aria-label={t('finance.common.selectRestaurant')}
          className={FILTER_CONTROL}
        >
          <option value="">{t('finance.common.selectRestaurant')}</option>
          {(Array.isArray(restaurants) ? restaurants : []).map(restaurant => (
            <option key={restaurant.id} value={restaurant.id}>
              {restaurant.name}
            </option>
          ))}
        </select>
        <input
          type="text"
          placeholder={t('finance.expenses.searchPlaceholder')}
          aria-label={t('finance.expenses.searchPlaceholder')}
          value={list.searchInput}
          onChange={(e) => list.setSearchInput(e.target.value)}
          className={`flex-1 min-w-[16rem] ${FILTER_CONTROL}`}
        />
        <select
          value={list.query.category}
          onChange={(e) => list.setFilter('category', e.target.value)}
          aria-label={t('finance.expenses.category')}
          className={FILTER_CONTROL}
        >
          <option value="">{t('finance.expenses.allCategories')}</option>
          {FILTER_CATEGORIES.map((category) => (
            <option key={category} value={category}>{t(`finance.expenses.categories.${category}`)}</option>
          ))}
        </select>
        <select
          value={list.query.status}
          onChange={(e) => list.setFilter('status', e.target.value)}
          aria-label={t('finance.expenses.status')}
          className={FILTER_CONTROL}
        >
          <option value="">{t('finance.expenses.allStatuses')}</option>
          {STATUSES.map((status) => (
            <option key={status} value={status}>{t(`finance.expenses.statuses.${status}`)}</option>
          ))}
        </select>
        <select
          value={list.query.paymentMethod}
          onChange={(e) => list.setFilter('paymentMethod', e.target.value)}
          aria-label={t('finance.expenses.paymentMethod')}
          className={FILTER_CONTROL}
        >
          <option value="">{t('finance.expenses.allPaymentMethods')}</option>
          {PAYMENT_METHODS.map((method) => (
            <option key={method} value={method}>{t(`finance.expenses.paymentMethods.${method}`)}</option>
          ))}
        </select>
        <select
          value={list.query.approved}
          onChange={(e) => list.setFilter('approved', e.target.value)}
          aria-label={t('finance.expenses.approval.all')}
          className={FILTER_CONTROL}
        >
          <option value="">{t('finance.expenses.approval.all')}</option>
          <option value="false">{t('finance.expenses.approval.awaiting')}</option>
          <option value="true">{t('finance.expenses.approval.approved')}</option>
        </select>
        <div className="flex items-center gap-2">
          <span className="text-sm text-gray-600 whitespace-nowrap">{t('finance.common.date')}</span>
          <input
            type="date"
            value={list.query.startDate}
            max={list.query.endDate || undefined}
            onChange={(e) => list.setFilter('startDate', e.target.value)}
            aria-label={t('common.startDate')}
            className="px-2 py-2 border border-gray-300 rounded-lg text-sm"
          />
          <span className="text-gray-400">–</span>
          <input
            type="date"
            value={list.query.endDate}
            min={list.query.startDate || undefined}
            onChange={(e) => list.setFilter('endDate', e.target.value)}
            aria-label={t('common.endDate')}
            className="px-2 py-2 border border-gray-300 rounded-lg text-sm"
          />
        </div>
        <button
          type="button"
          onClick={list.reset}
          disabled={!list.isFiltered}
          className="px-4 py-2 border border-gray-300 rounded-lg text-sm text-gray-700 hover:bg-gray-50 disabled:opacity-50 disabled:cursor-not-allowed"
        >
          {t('finance.common.resetFilters')}
        </button>
      </div>

      {/* Expenses List */}
      <div className="bg-white rounded-lg shadow overflow-hidden">
        <div className="overflow-x-auto">
          <table className="min-w-full divide-y divide-gray-200">
            <thead className="bg-gray-50">
              <tr>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.expenses.expenseNumber')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.common.date')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.expenses.category')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.expenses.description')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.expenses.vendor')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.expenses.linkedPO')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.expenses.amount')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.expenses.status')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.common.actions')}</th>
              </tr>
            </thead>
            {/* While another page or filter is on its way the rows on screen stay, dimmed, rather than
                the table collapsing to one line and springing back. */}
            <tbody
              className={`bg-white divide-y divide-gray-200 ${list.loading && list.rows.length > 0 ? 'opacity-60' : ''}`}
              aria-busy={list.loading}
            >
              {list.error ? (
                <tr>
                  <td colSpan="9" className="px-6 py-8 text-center">
                    <p className="text-gray-500 mb-3">{errorMessage(list.error)}</p>
                    <button
                      type="button"
                      onClick={list.reload}
                      className="px-4 py-2 rounded-md border text-sm font-medium hover:bg-gray-50"
                    >
                      {t('common.retry')}
                    </button>
                  </td>
                </tr>
              ) : list.rows.length === 0 ? (
                <tr>
                  <td colSpan="9" className="px-6 py-4 text-center text-gray-500">
                    {list.loading
                      ? t('finance.expenses.loading')
                      : selectedRestaurant
                        ? t('finance.expenses.noExpenses')
                        : t('finance.common.selectRestaurant')}
                  </td>
                </tr>
              ) : (
                list.rows.map((expense) => (
                  <tr key={expense.rowKey} className="hover:bg-gray-50">
                    <td className="px-6 py-4 whitespace-nowrap text-sm font-medium text-gray-900">{expense.expenseNumber}</td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm text-gray-500">{expense.expenseDate}</td>
                    <td className="px-6 py-4 whitespace-nowrap">{getCategoryBadge(expense.category)}</td>
                    <td className="px-6 py-4 text-sm text-gray-900">{expense.description}</td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm text-gray-500">{expense.vendor || '-'}</td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm">
                      {expense.purchaseOrderNumber ? (
                        <Link
                          to={`/finance/purchase-orders?search=${encodeURIComponent(expense.purchaseOrderNumber)}`}
                          className="flex items-center gap-1 text-blue-600 hover:text-blue-800"
                        >
                          <LinkIcon size={14} />
                          <span>{expense.purchaseOrderNumber}</span>
                        </Link>
                      ) : (
                        <span className="text-gray-400">-</span>
                      )}
                    </td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm font-medium text-gray-900">{money(expense.totalAmount)}</td>
                    <td className="px-6 py-4 whitespace-nowrap">{getStatusBadge(expense.paymentStatus)}</td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm font-medium">
                      <div className="flex gap-2">
                        {expense.payroll ? (
                          <span className="text-xs text-gray-400">{t('finance.expenses.managedInPayroll', 'Managed in Payroll')}</span>
                        ) : (<>
                        {!expense.approvedBy && (
                          <button
                            onClick={() => handleApprove(expense.id)}
                            className="text-green-600 hover:text-green-900"
                            title={t("common.buttons.approve")}
                          >
                            <Check size={18} />
                          </button>
                        )}
                        {expense.paymentStatus === 'UNPAID' && expense.approvedBy && (
                          <button
                            onClick={() => { setSelectedExpense(expense); setShowPaymentModal(true); }}
                            className="text-blue-600 hover:text-blue-900"
                            title={t("common.buttons.recordPayment")}
                          >
                            <Check size={18} />
                          </button>
                        )}
                        {expense.paymentStatus === 'UNPAID' && (
                          <button
                            onClick={() => handleDelete(expense.id)}
                            className="text-red-600 hover:text-red-900"
                            title={t("common.buttons.delete")}
                          >
                            <Trash2 size={18} />
                          </button>
                        )}
                        </>)}
                      </div>
                    </td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>
        {!list.error && (
          <TablePagination
            page={list.query.page}
            size={list.query.size}
            totalElements={list.total}
            totalPages={list.totalPages}
            onPageChange={list.setPage}
            onSizeChange={list.setSize}
          />
        )}
      </div>

      {/* Create/Edit Modal */}
      {showModal && (
        <div className="fixed inset-0 bg-black bg-opacity-50 flex items-center justify-center z-50 overflow-y-auto">
          <div className="bg-white rounded-lg p-6 w-full max-w-2xl my-8">
            <h2 className="text-xl font-bold mb-4">{t('finance.expenses.createNew')}</h2>

            <div className="grid grid-cols-2 gap-4 mb-4">
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.expenses.expenseDate')} *</label>
                <input
                  type="date"
                  value={formData.expenseDate}
                  onChange={(e) => setFormData({ ...formData, expenseDate: e.target.value })}
                  className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                />
              </div>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.expenses.category')} *</label>
                <select
                  value={formData.category}
                  onChange={(e) => setFormData({ ...formData, category: e.target.value })}
                  className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                >
                  {CATEGORIES.map((category) => (
                    <option key={category} value={category}>{t(`finance.expenses.categories.${category}`)}</option>
                  ))}
                </select>
              </div>
            </div>

            <div className="mb-4">
              <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.expenses.description')} *</label>
              <input
                type="text"
                value={formData.description}
                onChange={(e) => setFormData({ ...formData, description: e.target.value })}
                className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                placeholder={t('finance.expenses.description')}
              />
            </div>

            <div className="grid grid-cols-2 gap-4 mb-4">
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.expenses.vendor')}</label>
                <input
                  type="text"
                  value={formData.vendor}
                  onChange={(e) => setFormData({ ...formData, vendor: e.target.value })}
                  className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                />
              </div>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.expenses.referenceNumber')}</label>
                <input
                  type="text"
                  value={formData.referenceNumber}
                  onChange={(e) => setFormData({ ...formData, referenceNumber: e.target.value })}
                  className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                  placeholder={t('finance.expenses.referenceNumber')}
                />
              </div>
            </div>

            <div className="grid grid-cols-2 gap-4 mb-4">
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.expenses.amount')} *</label>
                <input
                  type="number"
                  value={formData.amount}
                  onChange={(e) => setFormData({ ...formData, amount: parseFloat(e.target.value) })}
                  className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                  min="0"
                  step="0.01"
                />
              </div>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.expenses.taxAmount')}</label>
                <input
                  type="number"
                  value={formData.taxAmount}
                  onChange={(e) => setFormData({ ...formData, taxAmount: parseFloat(e.target.value) })}
                  className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                  min="0"
                  step="0.01"
                />
              </div>
            </div>

            <div className="mb-4">
              <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.expenses.paymentMethod')}</label>
              <select
                value={formData.paymentMethod}
                onChange={(e) => setFormData({ ...formData, paymentMethod: e.target.value })}
                className="w-full px-3 py-2 border border-gray-300 rounded-lg"
              >
                <option value="CASH">{t('finance.expenses.paymentMethods.CASH')}</option>
                <option value="CARD">{t('finance.expenses.paymentMethods.CARD')}</option>
                <option value="BANK_TRANSFER">{t('finance.expenses.paymentMethods.BANK_TRANSFER')}</option>
                <option value="CHECK">{t('finance.expenses.paymentMethods.CHECK')}</option>
                <option value="OTHER">{t('finance.expenses.paymentMethods.OTHER')}</option>
              </select>
            </div>

            <div className="mb-4">
              <label className="flex items-start gap-3 cursor-pointer rounded-md border border-gray-200 px-3 py-2 hover:bg-gray-50">
                <input
                  type="checkbox"
                  checked={Boolean(formData.paidFromShiftDrawer)}
                  onChange={(e) => setFormData({ ...formData, paidFromShiftDrawer: e.target.checked })}
                  className="mt-1"
                />
                <span>
                  <span className="block text-sm font-medium text-gray-700">
                    {t('finance.expenses.paidFromShiftDrawer', 'Paid from shift cash drawer')}
                  </span>
                  <span className="block text-xs text-gray-500">
                    {t('finance.expenses.paidFromShiftDrawerHint',
                      'Tick this only if the cash physically came out of the till for your active shift. Budget / petty-cash / owner-paid expenses leave this off.')}
                  </span>
                </span>
              </label>
            </div>

            <div className="mb-4">
              <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.expenses.notes')}</label>
              <textarea
                value={formData.notes}
                onChange={(e) => setFormData({ ...formData, notes: e.target.value })}
                className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                rows="3"
              />
            </div>

            <div className="mb-4 flex items-center gap-2">
              <input
                type="checkbox"
                checked={formData.recurring}
                onChange={(e) => setFormData({ ...formData, recurring: e.target.checked })}
                className="h-4 w-4 text-blue-600 rounded"
              />
              <label className="text-sm font-medium text-gray-700">{t('finance.expenses.recurring')}</label>
              {formData.recurring && (
                <select
                  value={formData.recurringPeriod || ''}
                  onChange={(e) => setFormData({ ...formData, recurringPeriod: e.target.value })}
                  className="ml-4 px-3 py-1 border border-gray-300 rounded-lg text-sm"
                >
                  <option value="">{t('finance.expenses.recurringPeriod')}</option>
                  <option value="DAILY">{t('finance.expenses.recurringPeriods.DAILY')}</option>
                  <option value="WEEKLY">{t('finance.expenses.recurringPeriods.WEEKLY')}</option>
                  <option value="MONTHLY">{t('finance.expenses.recurringPeriods.MONTHLY')}</option>
                  <option value="QUARTERLY">{t('finance.expenses.recurringPeriods.QUARTERLY')}</option>
                  <option value="YEARLY">{t('finance.expenses.recurringPeriods.YEARLY')}</option>
                </select>
              )}
            </div>

            <div className="border-t pt-4 mb-4">
              <div className="text-right space-y-2">
                <div className="text-lg">
                  <span className="font-medium">{t('finance.expenses.amount')}:</span> {(parseFloat(formData.amount) || 0).toFixed(2)}
                </div>
                <div className="text-lg">
                  <span className="font-medium">{t('finance.expenses.taxAmount')}:</span> {(parseFloat(formData.taxAmount) || 0).toFixed(2)}
                </div>
                <div className="text-xl font-bold">
                  <span>{t('finance.common.total')}:</span> {((parseFloat(formData.amount) || 0) + (parseFloat(formData.taxAmount) || 0)).toFixed(2)}
                </div>
              </div>
            </div>

            <div className="flex justify-end gap-2">
              <button
                onClick={() => { setShowModal(false); resetForm(); }}
                className="px-4 py-2 border border-gray-300 rounded-lg hover:bg-gray-50"
              >
                {t('finance.common.cancel')}
              </button>
              <button
                onClick={handleSave}
                disabled={saving}
                className="px-4 py-2 bg-blue-600 text-white rounded-lg hover:bg-blue-700 disabled:opacity-50"
              >
                {saving ? t('finance.expenses.saving') : t('finance.expenses.createExpense')}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Payment Modal */}
      {showPaymentModal && selectedExpense && (
        <div className="fixed inset-0 bg-black bg-opacity-50 flex items-center justify-center z-50">
          <div className="bg-white rounded-lg p-6 w-full max-w-md">
            <h2 className="text-xl font-bold mb-4">{t('finance.expenses.recordPayment')}</h2>

            <div className="bg-gray-50 p-4 rounded-lg mb-4">
              <div className="mb-2">
                <div className="text-sm text-gray-600">{t('finance.expenses.expenseNumber')}</div>
                <div className="font-medium">{selectedExpense.expenseNumber}</div>
              </div>
              <div className="mb-2">
                <div className="text-sm text-gray-600">{t('finance.expenses.description')}</div>
                <div className="font-medium">{selectedExpense.description}</div>
              </div>
              <div className="border-t pt-2 mt-2">
                <div className="text-sm text-gray-600">{t('finance.expenses.amountToPay')}</div>
                <div className="text-2xl font-bold text-green-600">{selectedExpense.totalAmount?.toFixed(2)}</div>
              </div>
            </div>

            <p className="text-sm text-gray-600 mb-4">
              {t('finance.expenses.paymentConfirmation')}
            </p>

            <div className="flex justify-end gap-2">
              <button
                onClick={() => { setShowPaymentModal(false); setSelectedExpense(null); }}
                className="px-4 py-2 border border-gray-300 rounded-lg hover:bg-gray-50"
              >
                {t('finance.common.cancel')}
              </button>
              <button
                onClick={handleRecordPayment}
                disabled={saving}
                className="px-4 py-2 bg-green-600 text-white rounded-lg hover:bg-green-700 disabled:opacity-50"
              >
                {saving ? t('finance.expenses.saving') : t('finance.expenses.confirmPayment')}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};

export default Expenses;
