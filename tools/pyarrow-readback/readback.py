"""Reads an Arrow IPC file (.arrow), Arrow IPC stream (.arrows) or Parquet file (.parquet) with pyarrow and prints:
line 1: '# rows=<n> schema=<field:type,...>' then one canonical typed line per row (Xmlith TypedDigest encoding):
cells 'N' or 'V<payload>' joined by ';' -- integers decimal; bool 1/0; float64 16 hex digits of the raw IEEE bits;
decimal unscaled integer at the column scale (exact, via decimal.Decimal); string/binary hex of the UTF-8 bytes;
date32 epoch day; timestamp epoch count in its own unit. Values are never converted through float or JSON numbers.
Exit 2 on an unsupported type. Usage: readback.py FILE
"""
import decimal
import struct
import sys

import pyarrow as pa
import pyarrow.ipc as ipc
import pyarrow.parquet as pq


def load(path):
    if path.endswith('.parquet'):
        return pq.read_table(path)
    if path.endswith('.arrows'):
        with pa.OSFile(path, 'rb') as f:
            return ipc.open_stream(f).read_all()
    with pa.OSFile(path, 'rb') as f:
        return ipc.open_file(f).read_all()


def cells(col):
    t = col.type
    if pa.types.is_integer(t):
        return [None if v is None else str(v) for v in col.to_pylist()]
    if pa.types.is_boolean(t):
        return [None if v is None else ('1' if v else '0') for v in col.to_pylist()]
    if pa.types.is_float64(t):
        return [None if v is None else struct.pack('>d', v).hex() for v in col.to_pylist()]
    if pa.types.is_decimal(t):
        q = decimal.Decimal(1).scaleb(-t.scale)
        out = []
        for v in col.to_pylist():
            if v is None:
                out.append(None)
                continue
            with decimal.localcontext() as c:
                c.prec = 200
                u = v.scaleb(t.scale)
                if u != u.to_integral_value():
                    raise SystemExit('inexact decimal')
                out.append(str(int(u)))
        return out
    if pa.types.is_string(t) or pa.types.is_large_string(t):
        return [None if v is None else v.encode('utf-8').hex() for v in col.to_pylist()]
    if pa.types.is_date32(t):
        return [None if v is None else str(v) for v in col.cast(pa.int32()).to_pylist()]
    if pa.types.is_timestamp(t):
        return [None if v is None else str(v) for v in col.cast(pa.int64()).to_pylist()]
    print('unsupported type ' + str(t), file=sys.stderr)
    sys.exit(2)


def main():
    tbl = load(sys.argv[1])
    cols = [cells(tbl.column(i).combine_chunks()) for i in range(tbl.num_columns)]
    print('# rows=%d schema=%s' % (tbl.num_rows, ','.join('%s:%s' % (f.name, f.type) for f in tbl.schema)))
    for r in range(tbl.num_rows):
        print(';'.join('N' if c[r] is None else 'V' + c[r] for c in cols))


if __name__ == '__main__':
    main()
