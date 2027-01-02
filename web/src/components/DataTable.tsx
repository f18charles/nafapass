import type { ReactNode } from 'react';

export interface DataTableColumn<T> {
  header: string;
  cell: (row: T) => ReactNode;
}

interface DataTableProps<T> {
  rows: T[];
  columns: DataTableColumn<T>[];
  rowKey: (row: T) => string;
  empty?: ReactNode;
  caption?: string;
}

export function DataTable<T>({ rows, columns, rowKey, empty, caption }: DataTableProps<T>) {
  if (rows.length === 0) return <>{empty}</>;
  return (
    <div>
      <table className="hidden w-full border-collapse text-left md:table">
        {caption ? <caption className="pb-2 text-left text-sm text-ink-muted">{caption}</caption> : null}
        <thead>
          <tr className="border-b-2 border-ink">
            {columns.map((column) => (
              <th key={column.header} scope="col" className="px-2 py-2 text-sm font-bold">
                {column.header}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => (
            <tr key={rowKey(row)} className="border-b border-line align-top">
              {columns.map((column) => (
                <td key={column.header} className="px-2 py-3">
                  {column.cell(row)}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
      <div className="space-y-3 md:hidden">
        {rows.map((row) => (
          <dl key={rowKey(row)} className="rounded-xl border border-line bg-white p-3">
            {columns.map((column) => (
              <div key={column.header} className="border-b border-line py-2 last:border-0">
                <dt className="text-sm font-bold text-ink-muted">{column.header}</dt>
                <dd className="mt-1 text-base text-ink">{column.cell(row)}</dd>
              </div>
            ))}
          </dl>
        ))}
      </div>
    </div>
  );
}
