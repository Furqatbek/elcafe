import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import TablePagination from './TablePagination';

vi.mock('react-i18next', async () => (await import('../test/englishI18n')).default);

const show = (props) => {
  const onPageChange = vi.fn();
  const onSizeChange = vi.fn();
  const view = render(
    <TablePagination
      page={0}
      size={20}
      totalElements={47}
      totalPages={3}
      onPageChange={onPageChange}
      onSizeChange={onSizeChange}
      {...props}
    />,
  );
  return { onPageChange, onSizeChange, ...view };
};

const button = (name) => screen.getByRole('button', { name });

describe('TablePagination', () => {
  it('says which rows are on screen and which page that is, counting pages from one', () => {
    show({ page: 1 });

    expect(screen.getByTestId('pagination-range')).toHaveTextContent('Showing 21–40 of 47');
    expect(screen.getByTestId('pagination-page')).toHaveTextContent('Page 2 of 3');
  });

  it('ends the range at the last row when the last page is short', () => {
    show({ page: 2 });

    expect(screen.getByTestId('pagination-range')).toHaveTextContent('Showing 41–47 of 47');
  });

  it('on the first page offers only the way forward', () => {
    const { onPageChange } = show({ page: 0 });

    expect(button('First page')).toBeDisabled();
    expect(button('Previous page')).toBeDisabled();

    fireEvent.click(button('Next page'));
    fireEvent.click(button('Last page'));
    expect(onPageChange.mock.calls).toEqual([[1], [2]]);
  });

  it('on the last page offers only the way back', () => {
    const { onPageChange } = show({ page: 2 });

    expect(button('Next page')).toBeDisabled();
    expect(button('Last page')).toBeDisabled();

    fireEvent.click(button('Previous page'));
    fireEvent.click(button('First page'));
    expect(onPageChange.mock.calls).toEqual([[1], [0]]);
  });

  it('has nowhere to go when everything fits on one page', () => {
    show({ totalElements: 7, totalPages: 1 });

    for (const name of ['First page', 'Previous page', 'Next page', 'Last page']) {
      expect(button(name)).toBeDisabled();
    }
    expect(screen.getByTestId('pagination-range')).toHaveTextContent('Showing 1–7 of 7');
  });

  it('reports a new page size as a number', () => {
    const { onSizeChange } = show();
    const sizes = screen.getByRole('combobox', { name: 'Rows per page' });

    expect(sizes).toHaveValue('20');
    expect([...sizes.options].map((option) => option.textContent)).toEqual([
      '10 per page', '20 per page', '50 per page', '100 per page',
    ]);

    fireEvent.change(sizes, { target: { value: '50' } });
    expect(onSizeChange).toHaveBeenCalledWith(50);
  });

  it('still shows the page size in use when it is not one of the usual ones', () => {
    show({ size: 25 });

    const sizes = screen.getByRole('combobox', { name: 'Rows per page' });
    expect(sizes).toHaveValue('25');
    expect([...sizes.options].map((option) => option.value)).toEqual(['10', '20', '25', '50', '100']);
  });

  it('is not there at all when there are no rows to page through', () => {
    const { container } = show({ totalElements: 0, totalPages: 0 });

    expect(container).toBeEmptyDOMElement();
  });

  it('shows the last page, not an impossible range, for a page that no longer exists', () => {
    // The moment after the only row of page 3 was deleted: the list still says page 3, the server
    // says there are two. "Showing 41–40 of 40" is not something to put on screen even briefly.
    show({ page: 2, totalElements: 40, totalPages: 2 });

    expect(screen.getByTestId('pagination-range')).toHaveTextContent('Showing 21–40 of 40');
    expect(screen.getByTestId('pagination-page')).toHaveTextContent('Page 2 of 2');
    expect(button('Next page')).toBeDisabled();
  });
});
