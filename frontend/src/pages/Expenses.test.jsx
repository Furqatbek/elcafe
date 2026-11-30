import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import Expenses from './Expenses';
import { financialAPI, restaurantAPI } from '../services/api';
import { getCurrentRestaurantId } from '../utils/restaurant';

// The list — expenses and paid salaries together — is filtered, paged and totalled by the server.
// The page owes the reader the right question for every control, totals for everything that
// matches rather than for the twenty rows on screen, and a failure shown as a failure.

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
  financialAPI: {
    searchExpenses: vi.fn(),
    approveExpense: vi.fn(),
    recordExpensePayment: vi.fn(),
    deleteExpense: vi.fn(),
    createExpense: vi.fn(),
  },
  restaurantAPI: { getAll: vi.fn() },
}));

const expense = (n, overrides = {}) => ({
  rowKey: `expense-${n}`,
  id: n,
  payroll: false,
  expenseNumber: `EXP-${n}`,
  expenseDate: '2026-11-20',
  category: 'RENT',
  description: `Expense ${n}`,
  vendor: null,
  totalAmount: 1000 * n,
  paymentStatus: 'PAID',
  paymentMethod: 'CASH',
  purchaseOrderId: null,
  purchaseOrderNumber: null,
  approvedBy: 'boss',
  ...overrides,
});

const salary = (n) => ({
  rowKey: `payroll-${n}`,
  id: null,
  payroll: true,
  expenseNumber: `PAY-${n}`,
  expenseDate: '2026-11-25',
  category: 'PAYROLL',
  description: 'Aziza Yusupova (2026-11-01 — 2026-11-15)',
  vendor: null,
  totalAmount: 3000000,
  paymentStatus: 'PAID',
  paymentMethod: 'BANK_TRANSFER',
  purchaseOrderId: null,
  purchaseOrderNumber: null,
  approvedBy: 'boss',
});

/** The server's answer: one page of rows, and the totals for everything that matched. */
const answer = (rows, { total = rows.length, size = 20, totalAmount = 0, unpaidAmount = 0 } = {}) => ({
  data: {
    data: {
      content: rows,
      totalElements: total,
      totalPages: Math.ceil(total / size),
      size,
      totalAmount,
      unpaidAmount,
    },
  },
});

// "Now" is noon on 30 November 2026, so the month so far is the 1st to the 30th.
const AT_REST = {
  category: '', status: '', paymentMethod: '', approved: '',
  startDate: '2026-11-01', endDate: '2026-11-30',
  search: '', page: 0, size: 20,
};

const lastRequest = () => financialAPI.searchExpenses.mock.calls.at(-1);
const lastQuery = () => lastRequest()[1];

const open = (route = '/finance/expenses') =>
  render(
    <MemoryRouter initialEntries={[route]}>
      <Expenses />
    </MemoryRouter>,
  );

describe('Expenses', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    // Only the calendar is pinned; timers stay real so the page's own waiting behaves normally.
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date(2026, 10, 30, 12, 0));
    session.user = { restaurantId: 7, username: 'boss' };
    getCurrentRestaurantId.mockReturnValue(7);
    restaurantAPI.getAll.mockResolvedValue({
      data: { data: { content: [{ id: 7, name: 'Qahvoon' }, { id: 8, name: 'Qahvoon Chilonzor' }] } },
    });
    // 45 rows in three pages of twenty; each page's first row is named for the page.
    financialAPI.searchExpenses.mockImplementation(async (restaurantId, query) =>
      answer([expense(query.page + 1), expense(100 + query.page)], { total: 45, size: query.size }),
    );
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllEnvs();
  });

  describe('what it asks the server for', () => {
    it("starts with this month so far, for the signed-in user's own restaurant", async () => {
      open();

      expect(await screen.findByText('EXP-1')).toBeInTheDocument();
      expect(financialAPI.searchExpenses).toHaveBeenCalledTimes(1);
      expect(lastRequest()).toEqual([7, AT_REST]);
      expect(screen.getByLabelText('Start date')).toHaveValue('2026-11-01');
      expect(screen.getByLabelText('End date')).toHaveValue('2026-11-30');
    });

    it("takes the month from the reader's calendar, not from the UTC clock", async () => {
      // Half past midnight on 1 November in Tashkent is still 31 October in UTC. Reading the dates
      // off the UTC clock opened the month's expenses on the last day of the month before.
      vi.stubEnv('TZ', 'Asia/Tashkent');
      vi.setSystemTime(new Date('2026-10-31T19:30:00Z'));
      expect(new Date().getTimezoneOffset()).toBe(-300); // the zone really is in force for this test

      open();

      await screen.findByText('EXP-1');
      expect(lastQuery()).toMatchObject({ startDate: '2026-11-01', endDate: '2026-11-01' });
    });

    it('never asks for restaurant 1 on behalf of somebody who has not chosen one', async () => {
      session.user = { username: 'owner' };
      getCurrentRestaurantId.mockReturnValue(null);
      restaurantAPI.getAll.mockResolvedValue({ data: { data: { content: [{ id: 3, name: 'Oqtepa' }] } } });

      open();

      await waitFor(() => expect(financialAPI.searchExpenses).toHaveBeenCalled());
      expect(financialAPI.searchExpenses.mock.calls.map(([restaurantId]) => restaurantId)).toEqual([3]);
    });

    it.each([
      ['Category', 'RENT', { category: 'RENT' }],
      ['Category', 'COST_OF_GOODS_SOLD', { category: 'COST_OF_GOODS_SOLD' }],
      ['Category', 'PAYROLL', { category: 'PAYROLL' }],
      ['Status', 'UNPAID', { status: 'UNPAID' }],
      ['Payment Method', 'BANK_TRANSFER', { paymentMethod: 'BANK_TRANSFER' }],
      ['All Approval Statuses', 'false', { approved: 'false' }],
      ['All Approval Statuses', 'true', { approved: 'true' }],
      ['Start date', '2026-10-01', { startDate: '2026-10-01' }],
      ['Start date', '', { startDate: '' }],
      ['End date', '2026-11-15', { endDate: '2026-11-15' }],
    ])('sends "%s" = "%s" and goes back to the first page', async (control, value, expected) => {
      open();
      fireEvent.click(await screen.findByRole('button', { name: 'Next page' }));
      await waitFor(() => expect(lastQuery().page).toBe(1));

      fireEvent.change(screen.getByLabelText(control), { target: { value } });

      await waitFor(() => expect(lastQuery()).toEqual({ ...AT_REST, ...expected }));
    });

    it('sends a search once the typing pauses — one request for the word, from the first page', async () => {
      open();
      fireEvent.click(await screen.findByRole('button', { name: 'Next page' }));
      await waitFor(() => expect(lastQuery().page).toBe(1));
      financialAPI.searchExpenses.mockClear();

      const box = screen.getByPlaceholderText('Search by description or vendor...');
      for (const typed of ['r', 're', 'rent']) {
        fireEvent.change(box, { target: { value: typed } });
      }

      await waitFor(() => expect(financialAPI.searchExpenses).toHaveBeenCalled());
      expect(financialAPI.searchExpenses.mock.calls).toEqual([[7, { ...AT_REST, search: 'rent' }]]);
    });

    it('starts from the first page of the other restaurant when the restaurant changes', async () => {
      open();
      fireEvent.click(await screen.findByRole('button', { name: 'Next page' }));
      await waitFor(() => expect(lastQuery().page).toBe(1));
      await screen.findByRole('option', { name: 'Qahvoon Chilonzor' });

      fireEvent.change(screen.getByLabelText('Select Restaurant'), { target: { value: '8' } });

      await waitFor(() => expect(lastRequest()).toEqual([8, AT_REST]));
    });
  });

  describe('linked to from a purchase order', () => {
    it('opens searching for that expense in any month, and resets to this month', async () => {
      open('/finance/expenses?search=EXP-20260915-0003');

      await screen.findByText('EXP-1');
      expect(financialAPI.searchExpenses.mock.calls).toEqual([
        [7, { ...AT_REST, search: 'EXP-20260915-0003', startDate: '', endDate: '' }],
      ]);
      expect(screen.getByPlaceholderText('Search by description or vendor...')).toHaveValue('EXP-20260915-0003');

      fireEvent.click(screen.getByRole('button', { name: 'Reset Filters' }));

      await waitFor(() => expect(lastQuery()).toEqual(AT_REST));
      expect(screen.getByPlaceholderText('Search by description or vendor...')).toHaveValue('');
    });
  });

  describe('totals', () => {
    it('are for everything the filters match, not for the rows on screen', async () => {
      financialAPI.searchExpenses.mockResolvedValue(
        answer([expense(1), expense(2)], { total: 76, totalAmount: 69502300, unpaidAmount: 5350000 }),
      );
      open();

      await screen.findByText('EXP-1');
      expect(screen.getByTestId('total-expenses')).toHaveTextContent('69502300.00');
      expect(screen.getByTestId('unpaid-expenses')).toHaveTextContent('5350000.00');
      expect(screen.getByTestId('total-items')).toHaveTextContent('76');
    });

    it('read zero, not blank or NaN, before anything has loaded', async () => {
      financialAPI.searchExpenses.mockReturnValue(new Promise(() => {}));
      open();
      await screen.findByRole('option', { name: 'Qahvoon' }); // the rest of the page has settled

      expect(screen.getByTestId('total-expenses')).toHaveTextContent('0.00');
      expect(screen.getByTestId('unpaid-expenses')).toHaveTextContent('0.00');
      expect(screen.getByTestId('total-items')).toHaveTextContent('0');
      expect(screen.getByText('Loading expenses...')).toBeInTheDocument();
    });
  });

  describe('rows', () => {
    it('lists a paid salary beside the expenses, with nothing to do to it here', async () => {
      financialAPI.searchExpenses.mockResolvedValue(
        answer([salary(4), expense(9, { approvedBy: null, paymentStatus: 'UNPAID' })]),
      );
      open();

      const payroll = (await screen.findByText('PAY-4')).closest('tr');
      expect(within(payroll).getByText('Managed in Payroll')).toBeInTheDocument();
      expect(within(payroll).getByText('3000000.00')).toBeInTheDocument();
      expect(within(payroll).queryAllByRole('button')).toHaveLength(0);

      const unapproved = screen.getByText('EXP-9').closest('tr');
      expect(within(unapproved).getAllByRole('button').map((button) => button.title)).toEqual([
        'Approve', 'Delete',
      ]);
    });

    it('tells two salaries on one page apart', async () => {
      // Salaries have no expense id, so the id cannot be what identifies a row: two of them would
      // be the same row to React, which says so on the console and may redraw the wrong one.
      const complaints = vi.spyOn(console, 'error').mockImplementation(() => {});
      financialAPI.searchExpenses.mockResolvedValue(answer([salary(4), salary(5), expense(1)]));
      open();

      await screen.findByText('PAY-4');
      expect(screen.getByText('PAY-5')).toBeInTheDocument();
      expect(complaints.mock.calls.filter(([message]) => /same key|unique "key"/.test(String(message)))).toEqual([]);
      complaints.mockRestore();
    });

    it('links an expense to its purchase order by the order number, and only when there is one', async () => {
      financialAPI.searchExpenses.mockResolvedValue(
        answer([
          expense(1, { purchaseOrderId: 12, purchaseOrderNumber: 'PO-20261120-0007' }),
          expense(2, { purchaseOrderId: 13, purchaseOrderNumber: null }), // the order is gone
          expense(3),
        ]),
      );
      open();

      const link = await screen.findByRole('link', { name: 'PO-20261120-0007' });
      expect(link).toHaveAttribute('href', '/finance/purchase-orders?search=PO-20261120-0007');
      expect(screen.getAllByRole('link')).toHaveLength(1);
    });
  });

  describe('acting on an expense', () => {
    it('approves it and shows the page it was on again', async () => {
      financialAPI.approveExpense.mockResolvedValue({});
      financialAPI.searchExpenses.mockImplementation(async (restaurantId, query) =>
        answer([expense(10 + query.page, { approvedBy: null })], { total: 45 }),
      );
      open();
      fireEvent.click(await screen.findByRole('button', { name: 'Next page' }));
      const row = (await screen.findByText('EXP-11')).closest('tr');
      financialAPI.searchExpenses.mockClear();

      fireEvent.click(within(row).getByTitle('Approve'));

      await waitFor(() => expect(financialAPI.searchExpenses).toHaveBeenCalled());
      expect(financialAPI.approveExpense).toHaveBeenCalledWith(11, 'boss');
      expect(financialAPI.searchExpenses.mock.calls).toEqual([[7, { ...AT_REST, page: 1 }]]);
    });

    it('steps back a page when the last row of the last page is deleted', async () => {
      // Two pages; the second holds one unpaid expense. Deleting it leaves one page.
      let deleted = false;
      financialAPI.deleteExpense.mockImplementation(async () => { deleted = true; });
      financialAPI.searchExpenses.mockImplementation(async (restaurantId, query) => {
        const total = deleted ? 20 : 21;
        if (query.page === 0) return answer([expense(1)], { total });
        return answer(deleted ? [] : [expense(21, { paymentStatus: 'UNPAID' })], { total });
      });
      vi.spyOn(window, 'confirm').mockReturnValue(true);
      open();
      fireEvent.click(await screen.findByRole('button', { name: 'Next page' }));
      const row = (await screen.findByText('EXP-21')).closest('tr');

      fireEvent.click(within(row).getByTitle('Delete'));

      expect(await screen.findByText('EXP-1')).toBeInTheDocument();
      expect(financialAPI.deleteExpense).toHaveBeenCalledWith(21);
      expect(lastQuery().page).toBe(0);
      expect(screen.queryByText('No expenses found')).not.toBeInTheDocument();
      expect(screen.getByTestId('pagination-range')).toHaveTextContent('Showing 1–20 of 20');
    });
  });

  describe('the categories on offer', () => {
    it('lets the list be narrowed to payroll, but does not offer it for a new expense', async () => {
      // "Payroll" is not an expense category — salaries come from the payroll screen. Choosing it
      // in the form produced an expense the server refused.
      open();
      await screen.findByText('EXP-1');
      expect(within(screen.getByLabelText('Category')).getAllByRole('option').map((o) => o.value)).toEqual([
        '', 'RENT', 'UTILITIES', 'SUPPLIES', 'INVENTORY', 'MARKETING', 'INSURANCE', 'MAINTENANCE',
        'EQUIPMENT', 'LICENSES', 'TAXES', 'DELIVERY_COSTS', 'PROFESSIONAL_FEES', 'BANK_FEES', 'OTHER',
        'COST_OF_GOODS_SOLD', 'PAYROLL',
      ]);

      fireEvent.click(screen.getByRole('button', { name: 'Create New Expense' }));

      expect(screen.getAllByRole('option', { name: 'Rent' })).toHaveLength(2);
      expect(screen.getAllByRole('option', { name: 'Payroll' })).toHaveLength(1);
      expect(screen.getAllByRole('option', { name: 'Cost of goods sold' })).toHaveLength(1);
    });
  });

  describe('when the list cannot be loaded', () => {
    it('says so and offers another try, instead of claiming there are no expenses', async () => {
      financialAPI.searchExpenses.mockRejectedValueOnce({ response: { status: 500, data: {} } });
      open();

      expect(await screen.findByText('Something went wrong. Please try again.')).toBeInTheDocument();
      expect(screen.queryByText('No expenses found')).not.toBeInTheDocument();
      expect(screen.queryByTestId('pagination-range')).not.toBeInTheDocument();

      fireEvent.click(screen.getByRole('button', { name: 'Try again' }));

      expect(await screen.findByText('EXP-1')).toBeInTheDocument();
    });

    it('does not leave a footer describing rows that are no longer shown', async () => {
      open();
      await screen.findByText('EXP-1');
      financialAPI.searchExpenses.mockRejectedValueOnce({ response: { status: 500, data: {} } });

      fireEvent.click(screen.getByRole('button', { name: 'Next page' }));

      expect(await screen.findByText('Something went wrong. Please try again.')).toBeInTheDocument();
      expect(screen.queryByText('EXP-1')).not.toBeInTheDocument();
      expect(screen.queryByTestId('pagination-range')).not.toBeInTheDocument();

      fireEvent.click(screen.getByRole('button', { name: 'Try again' }));

      expect(await screen.findByText('EXP-2')).toBeInTheDocument();
      expect(screen.getByTestId('pagination-range')).toHaveTextContent('Showing 21–40 of 45');
    });
  });
});
