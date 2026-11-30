import { useState, useEffect, useMemo } from 'react';
import { errorMessage, notifyError, notifySuccess, notifyWarning } from '../lib/errors';
import { financialAPI, inventoryAPI, restaurantAPI, supplierAPI } from '../services/api';
import { useAuthStore } from '../store/authStore';
import { getCurrentRestaurantId } from '../utils/restaurant';
import { usePagedList } from '../hooks/usePagedList';
import TablePagination from '../components/TablePagination';
import { Plus, Trash2, Check, Package, Link as LinkIcon, Eye } from 'lucide-react';
import { Link, useLocation, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';

// The filters at rest: nothing narrowed. An empty value means "do not filter on this".
const NO_FILTERS = { status: '', paymentStatus: '', supplierId: '', startDate: '', endDate: '' };

const STATUSES = ['DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'ORDERED', 'PARTIALLY_RECEIVED', 'RECEIVED', 'CANCELLED'];
const PAYMENT_STATUSES = ['UNPAID', 'PARTIALLY_PAID', 'PAID'];

const FILTER_CONTROL =
  'px-4 py-2 border border-gray-300 rounded-lg focus:ring-2 focus:ring-blue-500 focus:border-transparent';

const PurchaseOrders = () => {
  const { t } = useTranslation();
  const { user } = useAuthStore();
  const location = useLocation();
  const [searchParams] = useSearchParams();
  const [restaurants, setRestaurants] = useState([]);
  const [ingredients, setIngredients] = useState([]);
  // Every supplier of the restaurant, retired ones included: an order placed with a supplier that
  // has since been switched off is still an order worth finding.
  const [suppliers, setSuppliers] = useState([]);
  // The signed-in user's own restaurant, not restaurant 1: asking for somebody else's is refused.
  const [selectedRestaurant, setSelectedRestaurant] = useState(() => getCurrentRestaurantId());
  const [saving, setSaving] = useState(false);
  const [showModal, setShowModal] = useState(false);
  const [prefillProcessed, setPrefillProcessed] = useState(false);
  const [showReceiveModal, setShowReceiveModal] = useState(false);
  const [showPaymentModal, setShowPaymentModal] = useState(false);
  const [showDetailsModal, setShowDetailsModal] = useState(false);
  const [selectedPO, setSelectedPO] = useState(null);

  // The server filters and pages the list. A link from the expenses screen arrives as ?search=<PO
  // number> and opens the list already narrowed to that order.
  const list = usePagedList(
    (query) =>
      selectedRestaurant
        ? financialAPI.searchPurchaseOrders(selectedRestaurant, query).then((res) => res.data.data)
        : null,
    {
      filters: NO_FILTERS,
      initial: searchParams.get('search') ? { search: searchParams.get('search') } : {},
      deps: [selectedRestaurant],
    },
  );

  // New orders can only be placed with suppliers that are still in use.
  const activeSuppliers = useMemo(() => suppliers.filter((s) => s.active === true), [suppliers]);

  const [formData, setFormData] = useState({
    restaurantId: getCurrentRestaurantId() || '',
    supplierId: '',
    supplierName: '',
    supplierContact: '',
    supplierAddress: '',
    orderDate: new Date().toISOString().split('T')[0],
    expectedDeliveryDate: '',
    taxAmount: 0,
    shippingCost: 0,
    notes: '',
    items: []
  });

  const [itemForm, setItemForm] = useState({
    ingredientId: '',
    itemName: '',
    description: '',
    sku: '',
    quantity: 1,
    unit: '',
    unitPrice: 0,
    notes: ''
  });

  const [receiveForm, setReceiveForm] = useState({
    actualDeliveryDate: new Date().toISOString().split('T')[0],
    receivedBy: user?.username || '',
    items: []
  });

  const [paymentForm, setPaymentForm] = useState({
    paymentDate: new Date().toISOString().split('T')[0],
    amount: 0,
    paymentMethod: 'BANK_TRANSFER',
    referenceNumber: '',
    notes: '',
    recordedBy: user?.username || ''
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

  useEffect(() => {
    if (selectedRestaurant) {
      loadIngredients(selectedRestaurant);
      loadSuppliers(selectedRestaurant);
    }
  }, [selectedRestaurant]);

  // Handle prefill data from inventory navigation
  useEffect(() => {
    if (location.state?.prefillData && activeSuppliers.length > 0 && ingredients.length > 0 && !prefillProcessed) {
      const prefill = location.state.prefillData;

      // Set restaurant if provided
      if (prefill.restaurantId && !selectedRestaurant) {
        setSelectedRestaurant(prefill.restaurantId);
        setFormData(prev => ({ ...prev, restaurantId: prefill.restaurantId }));
      }

      // Find and set supplier
      if (prefill.supplierId) {
        const supplier = activeSuppliers.find(s => s.id === parseInt(prefill.supplierId));
        if (supplier) {
          setFormData(prev => ({
            ...prev,
            supplierId: supplier.id.toString(),
            supplierName: supplier.name,
            supplierContact: supplier.contactPerson ?
              `${supplier.contactPerson}${supplier.phone ? ' - ' + supplier.phone : ''}` :
              supplier.phone || '',
            supplierAddress: supplier.address || ''
          }));
        }
      }

      // Pre-fill the item form with ingredient data
      if (prefill.ingredientId) {
        setItemForm({
          ingredientId: prefill.ingredientId.toString(),
          itemName: prefill.ingredientName || '',
          description: '',
          sku: prefill.sku || '',
          quantity: prefill.reorderQuantity || 1,
          unit: prefill.unit || '',
          unitPrice: prefill.unitPrice || 0,
          notes: ''
        });
      }

      // Open the modal
      setShowModal(true);
      setPrefillProcessed(true);

      // Clear the state to prevent re-processing
      window.history.replaceState({}, document.title);
    }
  }, [location.state, activeSuppliers, ingredients, prefillProcessed, selectedRestaurant]);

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

  // Another restaurant's orders start from its first page, and its suppliers are not this one's.
  const changeRestaurant = (restaurantId) => {
    setSelectedRestaurant(restaurantId);
    setFormData(prev => ({ ...prev, restaurantId }));
    setSuppliers([]);
    list.setFilter('supplierId', '');
  };

  const loadIngredients = async (restaurantId) => {
    try {
      const response = await inventoryAPI.getIngredients(restaurantId);
      setIngredients(response.data.data || []);
    } catch (error) {
      console.error('Failed to load ingredients:', error);
    }
  };

  const loadSuppliers = async (restaurantId) => {
    try {
      const response = await supplierAPI.getAll(restaurantId, false); // retired suppliers too: the filter lists them
      setSuppliers(response.data.data || []);
    } catch (error) {
      console.error('Failed to load suppliers:', error);
    }
  };

  const handleSupplierChange = (supplierId) => {
    if (!supplierId) {
      setFormData(prev => ({
        ...prev,
        supplierId: '',
        supplierName: '',
        supplierContact: '',
        supplierAddress: ''
      }));
      // Clear ingredient selection when supplier is cleared
      setItemForm(prev => ({
        ...prev,
        ingredientId: '',
        itemName: '',
        sku: '',
        unit: '',
        unitPrice: 0
      }));
      return;
    }

    const supplier = activeSuppliers.find(s => s.id === parseInt(supplierId));
    if (supplier) {
      setFormData(prev => ({
        ...prev,
        supplierId: supplier.id.toString(),
        supplierName: supplier.name,
        supplierContact: supplier.contactPerson ?
          `${supplier.contactPerson}${supplier.phone ? ' - ' + supplier.phone : ''}` :
          supplier.phone || '',
        supplierAddress: supplier.address || ''
      }));
      // Clear ingredient selection when supplier changes
      setItemForm(prev => ({
        ...prev,
        ingredientId: '',
        itemName: '',
        sku: '',
        unit: '',
        unitPrice: 0
      }));
    }
  };

  // Filter ingredients by selected supplier
  const filteredIngredients = formData.supplierId
    ? ingredients.filter(ing => ing.supplierId === parseInt(formData.supplierId))
    : ingredients;

  const handleIngredientChange = (ingredientId) => {
    if (!ingredientId) {
      setItemForm(prev => ({
        ...prev,
        ingredientId: '',
        itemName: '',
        sku: '',
        unit: '',
        unitPrice: 0
      }));
      return;
    }

    const ingredient = ingredients.find(i => i.id === parseInt(ingredientId));
    if (ingredient) {
      setItemForm(prev => ({
        ...prev,
        ingredientId: ingredient.id.toString(),
        itemName: ingredient.name,
        sku: ingredient.sku || '',
        unit: ingredient.unit || '',
        unitPrice: ingredient.costPerUnit || 0,
        quantity: ingredient.reorderQuantity || prev.quantity
      }));
    }
  };

  const handleAddItem = () => {
    if (!itemForm.itemName || !itemForm.quantity || !itemForm.unitPrice) {
      notifyWarning(t('finance.common.fillRequiredFields'));
      return;
    }

    const newItem = {
      ...itemForm,
      quantity: parseFloat(itemForm.quantity),
      unitPrice: parseFloat(itemForm.unitPrice),
      totalPrice: parseFloat(itemForm.quantity) * parseFloat(itemForm.unitPrice)
    };

    setFormData(prev => ({
      ...prev,
      items: [...prev.items, newItem]
    }));

    // Reset item form
    setItemForm({
      ingredientId: '',
      itemName: '',
      description: '',
      sku: '',
      quantity: 1,
      unit: '',
      unitPrice: 0,
      notes: ''
    });
  };

  const handleRemoveItem = (index) => {
    setFormData(prev => ({
      ...prev,
      items: prev.items.filter((_, i) => i !== index)
    }));
  };

  const handleSave = async () => {
    try {
      if (formData.items.length === 0) {
        notifyWarning(t('finance.purchaseOrders.messages.addAtLeastOneItem', 'Please add at least one item'));
        return;
      }

      setSaving(true);
      const submitData = {
        ...formData,
        restaurantId: selectedRestaurant, // Use selectedRestaurant directly to ensure it's always set
        supplierId: formData.supplierId ? parseInt(formData.supplierId) : null,
        supplierName: formData.supplierName || t('finance.purchaseOrders.unknownSupplier', 'Unknown Supplier'),
        // Server-side one-shot: PO is created, approved, fully received
        // and paid in a single transaction. No more click-by-click flow.
        autoFinalize: true,
        paymentMethod: 'CASH',
      };
      await financialAPI.createPurchaseOrder(submitData);
      notifySuccess(t('finance.purchaseOrders.messages.createSuccess'));
      setShowModal(false);
      resetForm();
      list.reloadFromTop();
    } catch (error) {
      console.error('Failed to create purchase order:', error);
      notifyError(error);
    } finally {
      setSaving(false);
    }
  };

  const handleApprove = async (id) => {
    try {
      await financialAPI.approvePurchaseOrder(id, user?.username || 'ADMIN');
      notifySuccess(t('finance.purchaseOrders.messages.approveSuccess'));
      list.reload();
    } catch (error) {
      console.error('Failed to approve purchase order:', error);
      notifyError(error);
    }
  };

  const handleReceive = async () => {
    try {
      setSaving(true);
      const receiveData = {
        ...receiveForm,
        items: receiveForm.items.filter(item => item.receivedQuantity > 0)
      };

      await financialAPI.receivePurchaseOrder(selectedPO.id, receiveData);
      notifySuccess(t('finance.purchaseOrders.messages.receiveSuccess'));
      setShowReceiveModal(false);
      setSelectedPO(null);
      list.reload();
    } catch (error) {
      console.error('Failed to receive purchase order:', error);
      notifyWarning(t('finance.purchaseOrders.messages.receiveError'));
    } finally {
      setSaving(false);
    }
  };

  const handleRecordPayment = async () => {
    try {
      setSaving(true);
      await financialAPI.recordPOPayment(selectedPO.id, paymentForm);
      notifySuccess(t('finance.purchaseOrders.messages.paymentSuccess'));
      setShowPaymentModal(false);
      setSelectedPO(null);
      list.reload();
    } catch (error) {
      console.error('Failed to record payment:', error);
      notifyWarning(t('finance.purchaseOrders.messages.paymentError'));
    } finally {
      setSaving(false);
    }
  };

  const openReceiveModal = (po) => {
    setSelectedPO(po);
    setReceiveForm({
      actualDeliveryDate: new Date().toISOString().split('T')[0],
      receivedBy: user?.username || '',
      items: (Array.isArray(po.items) ? po.items : []).map(item => ({
        itemId: item.id,
        receivedQuantity: item.quantity - (item.receivedQuantity || 0),
        notes: ''
      }))
    });
    setShowReceiveModal(true);
  };

  const openDetailsModal = (po) => {
    setSelectedPO(po);
    setShowDetailsModal(true);
  };

  const openPaymentModal = (po) => {
    setSelectedPO(po);
    const remainingAmount = po.totalAmount - (po.paidAmount || 0);
    setPaymentForm({
      paymentDate: new Date().toISOString().split('T')[0],
      amount: remainingAmount,
      paymentMethod: 'BANK_TRANSFER',
      referenceNumber: '',
      notes: '',
      recordedBy: user?.username || ''
    });
    setShowPaymentModal(true);
  };

  const resetForm = () => {
    setFormData({
      restaurantId: selectedRestaurant,
      supplierId: '',
      supplierName: '',
      supplierContact: '',
      supplierAddress: '',
      orderDate: new Date().toISOString().split('T')[0],
      expectedDeliveryDate: '',
      taxAmount: 0,
      shippingCost: 0,
      notes: '',
      items: []
    });
    setItemForm({
      ingredientId: '',
      itemName: '',
      description: '',
      sku: '',
      quantity: 1,
      unit: '',
      unitPrice: 0,
      notes: ''
    });
  };

  const getStatusBadge = (status) => {
    const statusColors = {
      DRAFT: 'bg-gray-100 text-gray-800',
      PENDING_APPROVAL: 'bg-yellow-100 text-yellow-800',
      APPROVED: 'bg-blue-100 text-blue-800',
      ORDERED: 'bg-purple-100 text-purple-800',
      PARTIALLY_RECEIVED: 'bg-orange-100 text-orange-800',
      RECEIVED: 'bg-green-100 text-green-800',
      CANCELLED: 'bg-red-100 text-red-800'
    };
    return <span className={`px-2 py-1 rounded-full text-xs font-medium ${statusColors[status] || 'bg-gray-100 text-gray-800'}`}>
      {t(`finance.purchaseOrders.statuses.${status}`)}
    </span>;
  };

  const getPaymentStatusBadge = (status) => {
    const statusColors = {
      UNPAID: 'bg-red-100 text-red-800',
      PARTIALLY_PAID: 'bg-yellow-100 text-yellow-800',
      PAID: 'bg-green-100 text-green-800'
    };
    return <span className={`px-2 py-1 rounded-full text-xs font-medium ${statusColors[status] || 'bg-gray-100 text-gray-800'}`}>
      {t(`finance.purchaseOrders.paymentStatuses.${status}`)}
    </span>;
  };

  const calculateSubtotal = () => {
    return formData.items.reduce((sum, item) => sum + (item.quantity * item.unitPrice), 0);
  };

  const calculateTotal = () => {
    const subtotal = calculateSubtotal();
    const tax = parseFloat(formData.taxAmount) || 0;
    const shipping = parseFloat(formData.shippingCost) || 0;
    return subtotal + tax + shipping;
  };

  return (
    <div className="p-6">
      <div className="flex justify-between items-center mb-6">
        <h1 className="text-2xl font-bold">{t('finance.purchaseOrders.title')}</h1>
        <button
          onClick={() => setShowModal(true)}
          className="flex items-center gap-2 px-4 py-2 bg-blue-600 text-white rounded-lg hover:bg-blue-700"
        >
          <Plus size={20} />
          {t('finance.purchaseOrders.createPO')}
        </button>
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
          placeholder={t('finance.purchaseOrders.searchPlaceholder')}
          aria-label={t('finance.purchaseOrders.searchPlaceholder')}
          value={list.searchInput}
          onChange={(e) => list.setSearchInput(e.target.value)}
          className={`flex-1 min-w-[16rem] ${FILTER_CONTROL}`}
        />
        <select
          value={list.query.status}
          onChange={(e) => list.setFilter('status', e.target.value)}
          aria-label={t('finance.common.status')}
          className={FILTER_CONTROL}
        >
          <option value="">{t('finance.common.allStatus')}</option>
          {STATUSES.map((status) => (
            <option key={status} value={status}>{t(`finance.purchaseOrders.statuses.${status}`)}</option>
          ))}
        </select>
        <select
          value={list.query.paymentStatus}
          onChange={(e) => list.setFilter('paymentStatus', e.target.value)}
          aria-label={t('finance.common.payment')}
          className={FILTER_CONTROL}
        >
          <option value="">{t('finance.purchaseOrders.allPaymentStatuses')}</option>
          {PAYMENT_STATUSES.map((status) => (
            <option key={status} value={status}>{t(`finance.purchaseOrders.paymentStatuses.${status}`)}</option>
          ))}
        </select>
        <select
          value={list.query.supplierId}
          onChange={(e) => list.setFilter('supplierId', e.target.value)}
          aria-label={t('finance.purchaseOrders.supplier')}
          className={FILTER_CONTROL}
        >
          <option value="">{t('finance.purchaseOrders.allSuppliers')}</option>
          {suppliers.map((supplier) => (
            <option key={supplier.id} value={supplier.id}>
              {supplier.name}{supplier.active === true ? '' : ` (${t('common.inactive')})`}
            </option>
          ))}
        </select>
        <div className="flex items-center gap-2">
          <span className="text-sm text-gray-600 whitespace-nowrap">{t('finance.purchaseOrders.orderDate')}</span>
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

      {/* Purchase Orders List */}
      <div className="bg-white rounded-lg shadow overflow-hidden">
        <div className="overflow-x-auto">
          <table className="min-w-full divide-y divide-gray-200">
            <thead className="bg-gray-50">
              <tr>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.purchaseOrders.poNumber')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.purchaseOrders.supplier')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.purchaseOrders.orderDate')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.common.totalAmount')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.common.status')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.common.payment')}</th>
                <th className="px-6 py-3 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.purchaseOrders.linkedExpense')}</th>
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
                  <td colSpan="8" className="px-6 py-8 text-center">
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
                  <td colSpan="8" className="px-6 py-4 text-center text-gray-500">
                    {list.loading
                      ? t('finance.common.loading')
                      : selectedRestaurant
                        ? t('finance.purchaseOrders.noPurchaseOrders')
                        : t('finance.common.selectRestaurant')}
                  </td>
                </tr>
              ) : (
                list.rows.map((po) => (
                  <tr key={po.id} className="hover:bg-gray-50">
                    <td className="px-6 py-4 whitespace-nowrap text-sm font-medium text-gray-900">{po.poNumber}</td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm text-gray-500">{po.supplierName}</td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm text-gray-500">{po.orderDate}</td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm text-gray-900">{po.totalAmount?.toFixed(2)}</td>
                    <td className="px-6 py-4 whitespace-nowrap">{getStatusBadge(po.status)}</td>
                    <td className="px-6 py-4 whitespace-nowrap">{getPaymentStatusBadge(po.paymentStatus)}</td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm">
                      {po.expenseId ? (
                        <Link
                          to={`/finance/expenses?search=${encodeURIComponent(po.expenseNumber)}`}
                          className="flex items-center gap-1 text-blue-600 hover:text-blue-800"
                        >
                          <LinkIcon size={14} />
                          <span>{po.expenseNumber}</span>
                        </Link>
                      ) : (
                        <span className="text-gray-400">-</span>
                      )}
                    </td>
                    <td className="px-6 py-4 whitespace-nowrap text-sm font-medium">
                      <div className="flex gap-2">
                        <button
                          onClick={() => openDetailsModal(po)}
                          className="text-gray-600 hover:text-gray-900"
                          title={t('finance.purchaseOrders.viewDetails')}
                        >
                          <Eye size={18} />
                        </button>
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
          <div className="bg-white rounded-lg p-6 w-full max-w-4xl my-8">
            <h2 className="text-xl font-bold mb-4">{t('finance.purchaseOrders.createPO')}</h2>

            <div className="grid grid-cols-2 gap-4 mb-4">
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.purchaseOrders.supplier')}</label>
                <select
                  value={formData.supplierId}
                  onChange={(e) => handleSupplierChange(e.target.value)}
                  className="w-full px-3 py-2 border border-gray-300 rounded-lg focus:ring-2 focus:ring-blue-500"
                >
                  <option value="">{t('finance.purchaseOrders.manualEntry', 'Manual Entry')}</option>
                  {activeSuppliers.map(supplier => (
                    <option key={supplier.id} value={supplier.id}>
                      {supplier.name} {supplier.code ? `(${supplier.code})` : ''}
                    </option>
                  ))}
                </select>
              </div>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.purchaseOrders.supplierName', 'Supplier Name')} *</label>
                <input
                  type="text"
                  value={formData.supplierName}
                  onChange={(e) => setFormData({ ...formData, supplierName: e.target.value })}
                  className={`w-full px-3 py-2 border border-gray-300 rounded-lg ${formData.supplierId ? 'bg-gray-50' : ''}`}
                  placeholder={t('finance.purchaseOrders.enterSupplierName', 'Enter supplier name')}
                  readOnly={!!formData.supplierId}
                />
              </div>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.purchaseOrders.supplierContact')}</label>
                <input
                  type="text"
                  value={formData.supplierContact}
                  onChange={(e) => setFormData({ ...formData, supplierContact: e.target.value })}
                  className={`w-full px-3 py-2 border border-gray-300 rounded-lg ${formData.supplierId ? 'bg-gray-50' : ''}`}
                  placeholder={formData.supplierId ? t('finance.purchaseOrders.autoPopulated') : t('finance.purchaseOrders.enterSupplierContact', 'Enter contact info')}
                />
              </div>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.purchaseOrders.orderDate')} *</label>
                <input
                  type="date"
                  value={formData.orderDate}
                  onChange={(e) => setFormData({ ...formData, orderDate: e.target.value })}
                  className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                />
              </div>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.purchaseOrders.expectedDelivery')}</label>
                <input
                  type="date"
                  value={formData.expectedDeliveryDate}
                  onChange={(e) => setFormData({ ...formData, expectedDeliveryDate: e.target.value })}
                  className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                />
              </div>
            </div>

            <div className="mb-4">
              <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.purchaseOrders.supplierAddress')}</label>
              <textarea
                value={formData.supplierAddress}
                onChange={(e) => setFormData({ ...formData, supplierAddress: e.target.value })}
                className="w-full px-3 py-2 border border-gray-300 rounded-lg bg-gray-50"
                rows="2"
                placeholder={t('finance.purchaseOrders.autoPopulated')}
              />
            </div>

            {/* Items Section */}
            <div className="mb-4 border-t pt-4">
              <h3 className="text-lg font-semibold mb-3">{t('finance.purchaseOrders.items')}</h3>

              {/* Add Item Form */}
              <div className="bg-gray-50 p-4 rounded-lg mb-4">
                <div className="grid grid-cols-4 gap-2 mb-2">
                  <div className="col-span-2">
                    <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.purchaseOrders.linkToIngredient')}</label>
                    <select
                      value={itemForm.ingredientId}
                      onChange={(e) => handleIngredientChange(e.target.value)}
                      className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                    >
                      <option value="">{t('finance.common.none')} ({t('finance.purchaseOrders.optional', 'Optional')})</option>
                      {(Array.isArray(filteredIngredients) ? filteredIngredients : []).map(ing => (
                        <option key={ing.id} value={ing.id}>
                          {ing.name} {ing.sku ? `(${ing.sku})` : ''}
                        </option>
                      ))}
                    </select>
                    {itemForm.ingredientId && (
                      <p className="text-xs text-blue-600 mt-1">{t('finance.purchaseOrders.autoPopulated')}</p>
                    )}
                    {formData.supplierId && filteredIngredients.length === 0 && (
                      <p className="text-xs text-orange-600 mt-1">{t('finance.purchaseOrders.noIngredientsForSupplier')}</p>
                    )}
                  </div>
                  <div className="col-span-2">
                    <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.purchaseOrders.itemName')} *</label>
                    <input
                      type="text"
                      value={itemForm.itemName}
                      onChange={(e) => setItemForm({ ...itemForm, itemName: e.target.value })}
                      className={`w-full px-3 py-2 border border-gray-300 rounded-lg ${itemForm.ingredientId ? 'bg-gray-50' : ''}`}
                      placeholder={t('finance.purchaseOrders.itemNamePlaceholder')}
                    />
                  </div>
                </div>
                <div className="grid grid-cols-4 gap-2 mb-2">
                  <div>
                    <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.common.quantity')} *</label>
                    <input
                      type="number"
                      value={itemForm.quantity}
                      onChange={(e) => setItemForm({ ...itemForm, quantity: e.target.value })}
                      className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                      min="0"
                      step="0.01"
                    />
                  </div>
                  <div>
                    <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.common.unit')}</label>
                    <input
                      type="text"
                      value={itemForm.unit}
                      onChange={(e) => setItemForm({ ...itemForm, unit: e.target.value })}
                      className={`w-full px-3 py-2 border border-gray-300 rounded-lg ${itemForm.ingredientId ? 'bg-gray-50' : ''}`}
                      placeholder={t('finance.purchaseOrders.unitPlaceholder')}
                    />
                  </div>
                  <div>
                    <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.common.unitPrice')} *</label>
                    <input
                      type="number"
                      value={itemForm.unitPrice}
                      onChange={(e) => setItemForm({ ...itemForm, unitPrice: e.target.value })}
                      className={`w-full px-3 py-2 border border-gray-300 rounded-lg ${itemForm.ingredientId ? 'bg-gray-50' : ''}`}
                      min="0"
                      step="0.01"
                    />
                  </div>
                  <div>
                    <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.purchaseOrders.sku')}</label>
                    <input
                      type="text"
                      value={itemForm.sku}
                      onChange={(e) => setItemForm({ ...itemForm, sku: e.target.value })}
                      className={`w-full px-3 py-2 border border-gray-300 rounded-lg ${itemForm.ingredientId ? 'bg-gray-50' : ''}`}
                    />
                  </div>
                </div>
                <button
                  onClick={handleAddItem}
                  className="mt-3 px-4 py-2 bg-blue-600 text-white rounded-lg hover:bg-blue-700"
                >
                  {t('finance.purchaseOrders.addItem')}
                </button>
              </div>

              {/* Items List */}
              {formData.items.length > 0 && (
                <div className="border rounded-lg overflow-hidden">
                  <table className="min-w-full">
                    <thead className="bg-gray-50">
                      <tr>
                        <th className="px-4 py-2 text-left text-xs font-medium text-gray-500">{t('finance.common.item')}</th>
                        <th className="px-4 py-2 text-left text-xs font-medium text-gray-500">{t('finance.common.quantity')}</th>
                        <th className="px-4 py-2 text-left text-xs font-medium text-gray-500">{t('finance.common.unitPrice')}</th>
                        <th className="px-4 py-2 text-left text-xs font-medium text-gray-500">{t('finance.common.total')}</th>
                        <th className="px-4 py-2 text-left text-xs font-medium text-gray-500">{t('finance.common.actions')}</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-gray-200">
                      {formData.items.map((item, index) => (
                        <tr key={index}>
                          <td className="px-4 py-2 text-sm">{item.itemName}</td>
                          <td className="px-4 py-2 text-sm">{item.quantity} {item.unit}</td>
                          <td className="px-4 py-2 text-sm">{item.unitPrice}</td>
                          <td className="px-4 py-2 text-sm">{(item.quantity * item.unitPrice).toFixed(2)}</td>
                          <td className="px-4 py-2 text-sm">
                            <button
                              onClick={() => handleRemoveItem(index)}
                              className="text-red-600 hover:text-red-900"
                            >
                              <Trash2 size={16} />
                            </button>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </div>

            {/* Totals */}
            <div className="border-t pt-4 mb-4">
              <div className="grid grid-cols-3 gap-4 mb-4">
                <div>
                  <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.common.taxAmount')}</label>
                  <input
                    type="number"
                    value={formData.taxAmount}
                    onChange={(e) => setFormData({ ...formData, taxAmount: e.target.value })}
                    className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                    min="0"
                    step="0.01"
                  />
                </div>
                <div>
                  <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.common.shippingCost')}</label>
                  <input
                    type="number"
                    value={formData.shippingCost}
                    onChange={(e) => setFormData({ ...formData, shippingCost: e.target.value })}
                    className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                    min="0"
                    step="0.01"
                  />
                </div>
              </div>

              <div className="text-right space-y-2">
                <div className="text-lg">
                  <span className="font-medium">{t('finance.common.subtotal')}:</span> {calculateSubtotal().toFixed(2)}
                </div>
                <div className="text-xl font-bold">
                  <span>{t('finance.common.total')}:</span> {calculateTotal().toFixed(2)}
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
                {saving ? t('finance.common.saving') : t('finance.purchaseOrders.createPO')}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Receive Modal */}
      {showReceiveModal && selectedPO && (
        <div className="fixed inset-0 bg-black bg-opacity-50 flex items-center justify-center z-50">
          <div className="bg-white rounded-lg p-6 w-full max-w-3xl">
            <h2 className="text-xl font-bold mb-4">{t('finance.purchaseOrders.receiveModalTitle')}: {selectedPO.poNumber}</h2>

            <div className="grid grid-cols-2 gap-4 mb-4">
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.purchaseOrders.actualDeliveryDate')}</label>
                <input
                  type="date"
                  value={receiveForm.actualDeliveryDate}
                  onChange={(e) => setReceiveForm({ ...receiveForm, actualDeliveryDate: e.target.value })}
                  className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                />
              </div>
              <div>
                <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.purchaseOrders.receivedBy')}</label>
                <input
                  type="text"
                  value={receiveForm.receivedBy}
                  onChange={(e) => setReceiveForm({ ...receiveForm, receivedBy: e.target.value })}
                  className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                />
              </div>
            </div>

            <div className="mb-4">
              <h3 className="font-semibold mb-2">{t('finance.purchaseOrders.itemsToReceive')}</h3>
              <div className="border rounded-lg overflow-hidden">
                <table className="min-w-full">
                  <thead className="bg-gray-50">
                    <tr>
                      <th className="px-4 py-2 text-left text-xs font-medium text-gray-500">{t('finance.common.item')}</th>
                      <th className="px-4 py-2 text-left text-xs font-medium text-gray-500">{t('finance.purchaseOrders.ordered')}</th>
                      <th className="px-4 py-2 text-left text-xs font-medium text-gray-500">{t('finance.purchaseOrders.alreadyReceived')}</th>
                      <th className="px-4 py-2 text-left text-xs font-medium text-gray-500">{t('finance.purchaseOrders.receiveNow')}</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-gray-200">
                    {(Array.isArray(selectedPO.items) ? selectedPO.items : []).map((item, index) => (
                      <tr key={item.id}>
                        <td className="px-4 py-2 text-sm">{item.itemName}</td>
                        <td className="px-4 py-2 text-sm">{item.quantity} {item.unit}</td>
                        <td className="px-4 py-2 text-sm">{item.receivedQuantity || 0} {item.unit}</td>
                        <td className="px-4 py-2 text-sm">
                          <input
                            type="number"
                            value={receiveForm.items[index]?.receivedQuantity || 0}
                            onChange={(e) => {
                              const newItems = [...receiveForm.items];
                              newItems[index].receivedQuantity = parseFloat(e.target.value);
                              setReceiveForm({ ...receiveForm, items: newItems });
                            }}
                            className="w-24 px-3 py-1 border border-gray-300 rounded"
                            min="0"
                            step="0.01"
                            max={item.quantity - (item.receivedQuantity || 0)}
                          />
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>

            <div className="flex justify-end gap-2">
              <button
                onClick={() => { setShowReceiveModal(false); setSelectedPO(null); }}
                className="px-4 py-2 border border-gray-300 rounded-lg hover:bg-gray-50"
              >
                {t('finance.common.cancel')}
              </button>
              <button
                onClick={handleReceive}
                disabled={saving}
                className="px-4 py-2 bg-blue-600 text-white rounded-lg hover:bg-blue-700 disabled:opacity-50"
              >
                {saving ? t('finance.common.recording') : t('finance.purchaseOrders.recordReceipt')}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Payment Modal */}
      {showPaymentModal && selectedPO && (
        <div className="fixed inset-0 bg-black bg-opacity-50 flex items-center justify-center z-50">
          <div className="bg-white rounded-lg p-6 w-full max-w-md">
            <h2 className="text-xl font-bold mb-4">{t('finance.purchaseOrders.recordPayment')}: {selectedPO.poNumber}</h2>

            <div className="mb-4">
              <div className="bg-gray-50 p-3 rounded-lg mb-4">
                <div className="flex justify-between mb-2">
                  <span className="text-sm text-gray-600">{t('finance.common.totalAmount')}:</span>
                  <span className="font-medium">{selectedPO.totalAmount?.toFixed(2)}</span>
                </div>
                <div className="flex justify-between mb-2">
                  <span className="text-sm text-gray-600">{t('finance.purchaseOrders.alreadyPaid')}:</span>
                  <span className="font-medium">{(selectedPO.paidAmount || 0).toFixed(2)}</span>
                </div>
                <div className="flex justify-between border-t pt-2">
                  <span className="text-sm font-semibold">{t('finance.common.remaining')}:</span>
                  <span className="font-bold text-red-600">
                    {(selectedPO.totalAmount - (selectedPO.paidAmount || 0)).toFixed(2)}
                  </span>
                </div>
              </div>

              <div className="space-y-4">
                <div>
                  <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.common.paymentDate')}</label>
                  <input
                    type="date"
                    value={paymentForm.paymentDate}
                    onChange={(e) => setPaymentForm({ ...paymentForm, paymentDate: e.target.value })}
                    className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                  />
                </div>
                <div>
                  <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.common.amount')}</label>
                  <input
                    type="number"
                    value={paymentForm.amount}
                    onChange={(e) => setPaymentForm({ ...paymentForm, amount: parseFloat(e.target.value) })}
                    className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                    min="0"
                    step="0.01"
                    max={selectedPO.totalAmount - (selectedPO.paidAmount || 0)}
                  />
                </div>
                <div>
                  <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.common.paymentMethod')}</label>
                  <select
                    value={paymentForm.paymentMethod}
                    onChange={(e) => setPaymentForm({ ...paymentForm, paymentMethod: e.target.value })}
                    className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                  >
                    <option value="CASH">{t('finance.expenses.paymentMethods.CASH')}</option>
                    <option value="CARD">{t('finance.expenses.paymentMethods.CARD')}</option>
                    <option value="BANK_TRANSFER">{t('finance.expenses.paymentMethods.BANK_TRANSFER')}</option>
                    <option value="CHECK">{t('finance.expenses.paymentMethods.CHECK')}</option>
                  </select>
                </div>
                <div>
                  <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.common.referenceNumber')}</label>
                  <input
                    type="text"
                    value={paymentForm.referenceNumber}
                    onChange={(e) => setPaymentForm({ ...paymentForm, referenceNumber: e.target.value })}
                    className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                    placeholder={t('finance.purchaseOrders.referenceNumberPlaceholder')}
                  />
                </div>
                <div>
                  <label className="block text-sm font-medium text-gray-700 mb-1">{t('finance.common.notes')}</label>
                  <textarea
                    value={paymentForm.notes}
                    onChange={(e) => setPaymentForm({ ...paymentForm, notes: e.target.value })}
                    className="w-full px-3 py-2 border border-gray-300 rounded-lg"
                    rows="2"
                  />
                </div>
              </div>
            </div>

            <div className="flex justify-end gap-2">
              <button
                onClick={() => { setShowPaymentModal(false); setSelectedPO(null); }}
                className="px-4 py-2 border border-gray-300 rounded-lg hover:bg-gray-50"
              >
                {t('finance.common.cancel')}
              </button>
              <button
                onClick={handleRecordPayment}
                disabled={saving}
                className="px-4 py-2 bg-green-600 text-white rounded-lg hover:bg-green-700 disabled:opacity-50"
              >
                {saving ? t('finance.common.recording') : t('finance.purchaseOrders.recordPayment')}
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Details Modal */}
      {showDetailsModal && selectedPO && (
        <div className="fixed inset-0 bg-black bg-opacity-50 flex items-center justify-center z-50 overflow-y-auto">
          <div className="bg-white rounded-lg p-6 w-full max-w-3xl my-8">
            <div className="flex justify-between items-start mb-4">
              <div>
                <h2 className="text-xl font-bold">
                  {t('finance.purchaseOrders.detailsTitle')}
                </h2>
                <p className="text-sm text-gray-500 mt-1">{selectedPO.poNumber}</p>
              </div>
              <button
                onClick={() => { setShowDetailsModal(false); setSelectedPO(null); }}
                className="text-gray-400 hover:text-gray-600 text-2xl leading-none"
                aria-label="Close"
              >
                &times;
              </button>
            </div>

            <div className="grid grid-cols-2 gap-4 text-sm mb-6">
              <div>
                <p className="text-gray-500">{t('finance.purchaseOrders.supplier')}</p>
                <p className="font-medium">{selectedPO.supplierName || '-'}</p>
              </div>
              <div>
                <p className="text-gray-500">{t('finance.purchaseOrders.orderDate')}</p>
                <p className="font-medium">{selectedPO.orderDate || '-'}</p>
              </div>
              <div>
                <p className="text-gray-500">{t('finance.common.status')}</p>
                <div>{getStatusBadge(selectedPO.status)}</div>
              </div>
              <div>
                <p className="text-gray-500">{t('finance.common.payment')}</p>
                <div>{getPaymentStatusBadge(selectedPO.paymentStatus)}</div>
              </div>
            </div>

            <h3 className="text-lg font-semibold mb-2">{t('finance.purchaseOrders.items')}</h3>
            <div className="border border-gray-200 rounded-lg overflow-hidden mb-6">
              <table className="min-w-full divide-y divide-gray-200">
                <thead className="bg-gray-50">
                  <tr>
                    <th className="px-4 py-2 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.purchaseOrders.itemName')}</th>
                    <th className="px-4 py-2 text-right text-xs font-medium text-gray-500 uppercase">{t('finance.common.quantity')}</th>
                    <th className="px-4 py-2 text-right text-xs font-medium text-gray-500 uppercase">{t('finance.purchaseOrders.received')}</th>
                    <th className="px-4 py-2 text-left text-xs font-medium text-gray-500 uppercase">{t('finance.common.unit')}</th>
                    <th className="px-4 py-2 text-right text-xs font-medium text-gray-500 uppercase">{t('finance.common.unitPrice')}</th>
                    <th className="px-4 py-2 text-right text-xs font-medium text-gray-500 uppercase">{t('finance.common.total')}</th>
                  </tr>
                </thead>
                <tbody className="bg-white divide-y divide-gray-200">
                  {(Array.isArray(selectedPO.items) ? selectedPO.items : []).length === 0 ? (
                    <tr>
                      <td colSpan="6" className="px-4 py-4 text-center text-sm text-gray-500">
                        {t('finance.common.noDataAvailable')}
                      </td>
                    </tr>
                  ) : (
                    selectedPO.items.map((item, idx) => (
                      <tr key={item.id ?? idx}>
                        <td className="px-4 py-2 text-sm text-gray-900">
                          <div className="font-medium">{item.itemName || item.ingredientName || '-'}</div>
                          {item.description && <div className="text-xs text-gray-500">{item.description}</div>}
                        </td>
                        <td className="px-4 py-2 text-sm text-right text-gray-900">{item.quantity}</td>
                        <td className="px-4 py-2 text-sm text-right text-gray-500">{item.receivedQuantity ?? 0}</td>
                        <td className="px-4 py-2 text-sm text-gray-500">{item.unit || '-'}</td>
                        <td className="px-4 py-2 text-sm text-right text-gray-900">{Number(item.unitPrice ?? 0).toFixed(2)}</td>
                        <td className="px-4 py-2 text-sm text-right text-gray-900 font-medium">
                          {(Number(item.quantity ?? 0) * Number(item.unitPrice ?? 0)).toFixed(2)}
                        </td>
                      </tr>
                    ))
                  )}
                </tbody>
              </table>
            </div>

            <div className="grid grid-cols-2 gap-4 text-sm mb-4">
              <div className="flex justify-between">
                <span className="text-gray-500">{t('finance.common.subtotal')}</span>
                <span className="font-medium">{Number(selectedPO.subtotal ?? 0).toFixed(2)}</span>
              </div>
              <div className="flex justify-between">
                <span className="text-gray-500">{t('finance.common.taxAmount')}</span>
                <span className="font-medium">{Number(selectedPO.taxAmount ?? 0).toFixed(2)}</span>
              </div>
              <div className="flex justify-between">
                <span className="text-gray-500">{t('finance.common.shippingCost')}</span>
                <span className="font-medium">{Number(selectedPO.shippingCost ?? 0).toFixed(2)}</span>
              </div>
              <div className="flex justify-between border-t pt-2 mt-1">
                <span className="font-semibold">{t('finance.common.totalAmount')}</span>
                <span className="font-bold">{Number(selectedPO.totalAmount ?? 0).toFixed(2)}</span>
              </div>
            </div>

            {selectedPO.notes && (
              <div className="mb-4">
                <p className="text-sm text-gray-500 mb-1">{t('finance.common.notes')}</p>
                <p className="text-sm text-gray-800 whitespace-pre-wrap">{selectedPO.notes}</p>
              </div>
            )}

            <div className="flex justify-end">
              <button
                onClick={() => { setShowDetailsModal(false); setSelectedPO(null); }}
                className="px-4 py-2 border border-gray-300 rounded-lg hover:bg-gray-50"
              >
                {t('finance.common.cancel')}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};

export default PurchaseOrders;
