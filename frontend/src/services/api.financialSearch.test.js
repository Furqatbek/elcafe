import { describe, it, expect, beforeEach, afterEach } from 'vitest';
import api, { financialAPI } from './api';

// What actually leaves the browser for the two finance searches. The screens hold every filter as a
// string, empty when it is not set; the server must never be sent the empty ones — "no status
// chosen" is not the status "" — and must always be sent the page, including the first, page 0.

let sent;
const realAdapter = api.defaults.adapter;

beforeEach(() => {
  sent = [];
  api.defaults.adapter = async (config) => {
    sent.push(config);
    return { data: { data: {} }, status: 200, statusText: 'OK', headers: {}, config };
  };
});
afterEach(() => {
  api.defaults.adapter = realAdapter;
});

/** The one request made, as the path and the query parameters the server will see. */
const request = () => {
  expect(sent).toHaveLength(1);
  const url = new URL(api.getUri(sent[0]), 'http://localhost');
  return { method: sent[0].method, path: url.pathname, query: Object.fromEntries(url.searchParams) };
};

describe('financialAPI.searchPurchaseOrders', () => {
  it('sends the filters that are set, the page and the restaurant — and nothing that is blank', async () => {
    await financialAPI.searchPurchaseOrders(7, {
      status: '', paymentStatus: 'UNPAID', supplierId: '', startDate: '', endDate: '2026-11-30',
      search: '', page: 0, size: 20,
    });

    const { method, path, query } = request();
    expect(method).toBe('get');
    expect(path).toMatch(/\/financial\/purchase-orders\/search$/);
    expect(query).toEqual({
      restaurantId: '7', paymentStatus: 'UNPAID', endDate: '2026-11-30', page: '0', size: '20',
    });
  });
});

describe('financialAPI.searchExpenses', () => {
  it('sends the filters that are set, the page and the restaurant — and nothing that is blank', async () => {
    await financialAPI.searchExpenses(7, {
      category: 'PAYROLL', status: '', paymentMethod: '', approved: 'false',
      startDate: '2026-11-01', endDate: '', search: 'базар 50%', page: 2, size: 50,
    });

    const { method, path, query } = request();
    expect(method).toBe('get');
    expect(path).toMatch(/\/financial\/expenses\/search$/);
    expect(query).toEqual({
      restaurantId: '7', category: 'PAYROLL', approved: 'false', startDate: '2026-11-01',
      search: 'базар 50%', page: '2', size: '50',
    });
  });

  it('asks for the restaurant it was given, whatever else the query carries', async () => {
    await financialAPI.searchExpenses(7, { restaurantId: 9, page: 0, size: 20 });

    expect(request().query.restaurantId).toBe('7');
  });

  it('leaves out filters that are null or missing as well as empty ones', async () => {
    await financialAPI.searchExpenses(7, { category: null, status: undefined, page: 0, size: 20 });

    expect(request().query).toEqual({ restaurantId: '7', page: '0', size: '20' });
  });
});
