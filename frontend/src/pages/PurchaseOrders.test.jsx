import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import PurchaseOrders from './PurchaseOrders';
import { financialAPI, restaurantAPI, supplierAPI, inventoryAPI } from '../services/api';
import { getCurrentRestaurantId } from '../utils/restaurant';

// The list is filtered and paged by the server. What the page owes the reader is that every control
// reaches the server as the right question, that a change of question starts again from the first
// page, and that a failed answer is shown as a failure — the page used to swallow it and say
// "No purchase orders found".

const session = vi.hoisted(() => ({ user: { restaurantId: 7, username: 'boss' } }));

vi.mock('react-i18next', async () => (await import('../test/englishI18n')).default);
vi.mock('../lib/errors', async (importOriginal) => ({
  ...(await importOriginal()),
  notifyError: vi.fn(),
  notifySuccess: vi.fn(),
  notifyWarning: vi.fn(),
}));
vi.mock('../store/authStore', () => ({ useAuthStore: () => ({ user: session.user }) }));
vi.mock('../utils/restaurant', () => ({ getCurrentRestaurantId: vi.fn() }));
vi.mock('../services/api', () => ({
  financialAPI: { searchPurchaseOrders: vi.fn() },
  inventoryAPI: { getIngredients: vi.fn() },
  restaurantAPI: { getAll: vi.fn() },
  supplierAPI: { getAll: vi.fn() },
}));

const order = (n, overrides = {}) => ({
  id: n,
  poNumber: `PO-${n}`,
  supplierName: 'Chorsu Bazaar',
  orderDate: '2026-11-20',
  totalAmount: 1000 * n,
  status: 'RECEIVED',
  paymentStatus: 'PAID',
  expenseId: null,
  expenseNumber: null,
  items: [],
  ...overrides,
});

/** The server's answer: the rows of one page, out of `total` that match. */
const answer = (rows, total = rows.length, size = 20) => ({
  data: { data: { content: rows, totalElements: total, totalPages: Math.ceil(total / size), size } },
});

const AT_REST = {
  status: '', paymentStatus: '', supplierId: '', startDate: '', endDate: '', search: '', page: 0, size: 20,
};

const lastRequest = () => financialAPI.searchPurchaseOrders.mock.calls.at(-1);
const lastQuery = () => lastRequest()[1];

const open = (route = '/finance/purchase-orders') =>
  render(
    <MemoryRouter initialEntries={[route]}>
      <PurchaseOrders />
    </MemoryRouter>,
  );

describe('PurchaseOrders', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    session.user = { restaurantId: 7, username: 'boss' };
    getCurrentRestaurantId.mockReturnValue(7);
    restaurantAPI.getAll.mockResolvedValue({
      data: { data: { content: [{ id: 7, name: 'Qahvoon' }, { id: 8, name: 'Qahvoon Chilonzor' }] } },
    });
    inventoryAPI.getIngredients.mockResolvedValue({ data: { data: [] } });
    supplierAPI.getAll.mockResolvedValue({
      data: {
        data: [
          { id: 12, name: 'Chorsu Bazaar', active: true },
          { id: 13, name: 'Old Bazaar', active: false },
        ],
      },
    });
    // 45 orders in three pages of twenty; each page's first row is named for the page.
    financialAPI.searchPurchaseOrders.mockImplementation(async (restaurantId, query) =>
      answer([order(query.page + 1), order(100 + query.page)], 45, query.size),
    );
  });

  describe('what it asks the server for', () => {
    it("starts with the first page of the signed-in user's own restaurant, nothing narrowed", async () => {
      open();

      expect(await screen.findByText('PO-1')).toBeInTheDocument();
      expect(financialAPI.searchPurchaseOrders).toHaveBeenCalledTimes(1);
      expect(lastRequest()).toEqual([7, AT_REST]);
    });

    it('never asks for restaurant 1 on behalf of somebody who has not chosen one', async () => {
      // Nobody pinned and nothing remembered: the page takes the first restaurant the user can
      // see. It used to start from a hard-coded 1 — somebody else's restaurant for most tenants.
      session.user = { username: 'owner' };
      getCurrentRestaurantId.mockReturnValue(null);
      restaurantAPI.getAll.mockResolvedValue({ data: { data: { content: [{ id: 3, name: 'Oqtepa' }] } } });

      open();

      await waitFor(() => expect(financialAPI.searchPurchaseOrders).toHaveBeenCalled());
      expect(financialAPI.searchPurchaseOrders.mock.calls.map(([restaurantId]) => restaurantId)).toEqual([3]);
    });

    it.each([
      ['Status', 'RECEIVED', { status: 'RECEIVED' }],
      ['Status', 'CANCELLED', { status: 'CANCELLED' }],
      ['Payment', 'PARTIALLY_PAID', { paymentStatus: 'PARTIALLY_PAID' }],
      ['Supplier', '12', { supplierId: '12' }],
      ['Start date', '2026-11-01', { startDate: '2026-11-01' }],
      ['End date', '2026-11-30', { endDate: '2026-11-30' }],
    ])('sends "%s" = %s and goes back to the first page', async (control, value, expected) => {
      open();
      await screen.findByRole('option', { name: 'Chorsu Bazaar' });
      fireEvent.click(await screen.findByRole('button', { name: 'Next page' }));
      await waitFor(() => expect(lastQuery().page).toBe(1));

      fireEvent.change(screen.getByLabelText(control), { target: { value } });

      await waitFor(() => expect(lastQuery()).toEqual({ ...AT_REST, ...expected }));
    });

    it('sends a search once the typing pauses — one request for the word, from the first page', async () => {
      open();
      fireEvent.click(await screen.findByRole('button', { name: 'Next page' }));
      await waitFor(() => expect(lastQuery().page).toBe(1));
      financialAPI.searchPurchaseOrders.mockClear();

      const box = screen.getByPlaceholderText('Search by supplier or PO number...');
      for (const typed of ['c', 'ch', 'chorsu']) {
        fireEvent.change(box, { target: { value: typed } });
      }
      expect(box).toHaveValue('chorsu');

      await waitFor(() => expect(financialAPI.searchPurchaseOrders).toHaveBeenCalled());
      expect(financialAPI.searchPurchaseOrders.mock.calls).toEqual([[7, { ...AT_REST, search: 'chorsu' }]]);
    });

    it('opens already searching when it is linked to with ?search=', async () => {
      open('/finance/purchase-orders?search=PO-20261130-0007');

      await screen.findByText('PO-1');
      expect(financialAPI.searchPurchaseOrders.mock.calls).toEqual([
        [7, { ...AT_REST, search: 'PO-20261130-0007' }],
      ]);
      expect(screen.getByPlaceholderText('Search by supplier or PO number...')).toHaveValue('PO-20261130-0007');
    });
  });

  describe('paging', () => {
    it('moves between pages and says where it is', async () => {
      open();
      await screen.findByText('PO-1');
      expect(screen.getByTestId('pagination-range')).toHaveTextContent('Showing 1–20 of 45');

      fireEvent.click(screen.getByRole('button', { name: 'Next page' }));

      expect(await screen.findByText('PO-2')).toBeInTheDocument();
      expect(lastQuery()).toEqual({ ...AT_REST, page: 1 });
      expect(screen.getByTestId('pagination-range')).toHaveTextContent('Showing 21–40 of 45');
      expect(screen.getByTestId('pagination-page')).toHaveTextContent('Page 2 of 3');

      fireEvent.click(screen.getByRole('button', { name: 'Last page' }));
      expect(await screen.findByText('PO-3')).toBeInTheDocument();
      expect(screen.getByTestId('pagination-range')).toHaveTextContent('Showing 41–45 of 45');
    });

    it('asks for bigger pages from the start of the list', async () => {
      open();
      fireEvent.click(await screen.findByRole('button', { name: 'Next page' }));
      await waitFor(() => expect(lastQuery().page).toBe(1));

      fireEvent.change(screen.getByRole('combobox', { name: 'Rows per page' }), { target: { value: '50' } });

      await waitFor(() => expect(lastQuery()).toEqual({ ...AT_REST, size: 50 }));
    });

    it('keeps the rows on screen, marked busy, while the next page is on its way', async () => {
      let deliver;
      open();
      await screen.findByText('PO-1');
      financialAPI.searchPurchaseOrders.mockImplementationOnce(
        () => new Promise((resolve) => { deliver = () => resolve(answer([order(2)], 45)); }),
      );

      fireEvent.click(screen.getByRole('button', { name: 'Next page' }));
      await waitFor(() => expect(lastQuery().page).toBe(1));

      const rows = screen.getByText('PO-1').closest('tbody');
      expect(rows).toHaveAttribute('aria-busy', 'true');
      expect(screen.queryByText('Loading...')).not.toBeInTheDocument();

      deliver();
      expect(await screen.findByText('PO-2')).toBeInTheDocument();
      expect(screen.queryByText('PO-1')).not.toBeInTheDocument();
      expect(rows).toHaveAttribute('aria-busy', 'false');
    });

    it('has no footer when nothing matches', async () => {
      financialAPI.searchPurchaseOrders.mockResolvedValue(answer([]));
      open();

      expect(await screen.findByText('No purchase orders found')).toBeInTheDocument();
      expect(screen.queryByTestId('pagination-range')).not.toBeInTheDocument();
    });
  });

  describe('resetting the filters', () => {
    it('is offered only when something is narrowed, and clears all of it at once', async () => {
      open();
      await screen.findByRole('option', { name: 'Chorsu Bazaar' });
      const reset = screen.getByRole('button', { name: 'Reset Filters' });
      expect(reset).toBeDisabled();

      fireEvent.change(screen.getByLabelText('Status'), { target: { value: 'DRAFT' } });
      fireEvent.change(screen.getByLabelText('Supplier'), { target: { value: '13' } });
      fireEvent.change(screen.getByLabelText('Start date'), { target: { value: '2026-11-01' } });
      const box = screen.getByPlaceholderText('Search by supplier or PO number...');
      fireEvent.change(box, { target: { value: 'old' } });
      await waitFor(() =>
        expect(lastQuery()).toEqual({
          ...AT_REST, status: 'DRAFT', supplierId: '13', startDate: '2026-11-01', search: 'old',
        }),
      );
      expect(reset).toBeEnabled();

      fireEvent.click(reset);

      await waitFor(() => expect(lastQuery()).toEqual(AT_REST));
      expect(box).toHaveValue('');
      expect(screen.getByLabelText('Status')).toHaveValue('');
      expect(screen.getByLabelText('Supplier')).toHaveValue('');
      expect(screen.getByLabelText('Start date')).toHaveValue('');
      expect(reset).toBeDisabled();
    });
  });

  describe('when the list cannot be loaded', () => {
    it('says so and offers another try, instead of claiming there are no orders', async () => {
      financialAPI.searchPurchaseOrders.mockRejectedValueOnce({ response: { status: 500, data: {} } });
      open();

      expect(await screen.findByText('Something went wrong. Please try again.')).toBeInTheDocument();
      expect(screen.queryByText('No purchase orders found')).not.toBeInTheDocument();
      expect(screen.queryByTestId('pagination-range')).not.toBeInTheDocument();

      fireEvent.click(screen.getByRole('button', { name: 'Try again' }));

      expect(await screen.findByText('PO-1')).toBeInTheDocument();
      expect(screen.queryByText('Something went wrong. Please try again.')).not.toBeInTheDocument();
    });

    it('does not leave a footer describing rows that are no longer shown', async () => {
      // The first page loaded; the second did not. "Showing 21–40 of 45" under an error message
      // would describe a table that is not there.
      open();
      await screen.findByText('PO-1');
      financialAPI.searchPurchaseOrders.mockRejectedValueOnce({ response: { status: 500, data: {} } });

      fireEvent.click(screen.getByRole('button', { name: 'Next page' }));

      expect(await screen.findByText('Something went wrong. Please try again.')).toBeInTheDocument();
      expect(screen.queryByText('PO-1')).not.toBeInTheDocument();
      expect(screen.queryByTestId('pagination-range')).not.toBeInTheDocument();

      // Trying again asks for the page that failed, not the one that was showing before it.
      fireEvent.click(screen.getByRole('button', { name: 'Try again' }));

      expect(await screen.findByText('PO-2')).toBeInTheDocument();
      expect(screen.getByTestId('pagination-range')).toHaveTextContent('Showing 21–40 of 45');
    });

    it("shows the server's reason when it gives one", async () => {
      financialAPI.searchPurchaseOrders.mockRejectedValueOnce({
        response: { status: 400, data: { error: 'BAD_REQUEST', message: 'startDate must be a date' } },
      });
      open();

      expect(await screen.findByText('startDate must be a date')).toBeInTheDocument();
    });
  });

  describe('suppliers', () => {
    it('can be filtered by one that has been retired, but new orders go only to those in use', async () => {
      open();

      // Everything is asked for — not just the active ones — so that old orders stay findable.
      await waitFor(() => expect(supplierAPI.getAll).toHaveBeenCalledWith(7, false));
      const filter = screen.getByLabelText('Supplier');
      await within(filter).findByRole('option', { name: 'Chorsu Bazaar' });
      expect(within(filter).getAllByRole('option').map((option) => option.textContent)).toEqual([
        'All Suppliers', 'Chorsu Bazaar', 'Old Bazaar (Inactive)',
      ]);

      fireEvent.click(screen.getByRole('button', { name: 'Create Purchase Order' }));

      expect(screen.getAllByRole('option', { name: 'Chorsu Bazaar' })).toHaveLength(2);
      expect(screen.getAllByRole('option', { name: /Old Bazaar/ })).toHaveLength(1);
    });

    it("drops the supplier filter when the restaurant changes — the suppliers are the other restaurant's", async () => {
      open();
      await screen.findByRole('option', { name: 'Chorsu Bazaar' });
      fireEvent.change(screen.getByLabelText('Supplier'), { target: { value: '12' } });
      fireEvent.change(screen.getByLabelText('Status'), { target: { value: 'RECEIVED' } });
      await waitFor(() => expect(lastQuery()).toMatchObject({ supplierId: '12', status: 'RECEIVED' }));
      fireEvent.click(screen.getByRole('button', { name: 'Next page' }));
      await waitFor(() => expect(lastQuery().page).toBe(1));
      await screen.findByRole('option', { name: 'Qahvoon Chilonzor' });

      fireEvent.change(screen.getByLabelText('Select Restaurant'), { target: { value: '8' } });

      await waitFor(() => expect(lastRequest()).toEqual([8, { ...AT_REST, status: 'RECEIVED' }]));
      expect(supplierAPI.getAll).toHaveBeenLastCalledWith(8, false);
    });
  });

  describe('the linked expense', () => {
    it('opens the expenses screen searching for that expense', async () => {
      financialAPI.searchPurchaseOrders.mockResolvedValue(
        answer([order(1, { expenseId: 5, expenseNumber: 'EXP-20261120-0005' }), order(2)]),
      );
      open();

      const link = await screen.findByRole('link', { name: 'EXP-20261120-0005' });
      expect(link).toHaveAttribute('href', '/finance/expenses?search=EXP-20261120-0005');
      expect(screen.getAllByRole('link')).toHaveLength(1);
    });
  });
});
