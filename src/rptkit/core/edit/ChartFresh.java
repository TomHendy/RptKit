package rptkit.core.edit;

import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import rptkit.core.chart.Tf3;

/**
 * The template the SDK gives a chart it changes to each type, before it carries the old chart's fonts over (made by
 * the SDK from the public test report shop.rpt, its fonts' pitch set: its chart changed to a pie, then to each type;
 * the types that keep the old subtype from the bar). Font faces the SDK made for the definition's fonts are left out.
 * Bar's is kept whole, the others as the records they change in it.
 */
final class ChartFresh {
	private ChartFresh() {}

	static final String BASE = ""
		+ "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"
		+ "kjK/EV6fxVse4y3NQpnebPALc2T+89/q6a1N";

	static final Map<String, String> DELTA = new HashMap<>();
	static {
		DELTA.put("Line", ""
			+ "eNqtzrEOAUEQBuB/du7suXMoJFuSeAsVnUIi0aoUCo3GI6g8i2i9BxoPoj9nlYe7i//PNjM782UEovYC04faKwZTzLDBFmvs8ClqbzDIn4os1D5gJC9E"
			+ "cFa3Ry/L5pEgzgczn9eK/16pO2EELKN3q248knpEGIhhIMpAAgYSMpAGA7EMJGIgTQYSM5CEgbQYSMpA2gykw0C6/yETdQeMgXtSHBgWOvKLCjwlFamw"
			+ "nDIVKZRT+oWS+lTAuOr4BK5zNLE=");
		DELTA.put("Area", ""
			+ "eNpjZGBkZr/IwCTBwMx+iUHBg8GRoYghlSGRATtgZr/MwMTIwMTAzMgYxMz+BcJhZGTYxizezCDy/78/ByMDF1DhfzAAaQFJMzYzi3cyODAw3ODGNFMQ"
			+ "Q4QRh+1gm1jARjESaRQrYaOYiDSKgbBRzDiMYiTdKBZquGo1AEKTGk8=");
		DELTA.put("Pie", ""
			+ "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");
		DELTA.put("Doughnut", ""
			+ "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");
		DELTA.put("3DRiser", ""
			+ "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");
		DELTA.put("3DSurface", ""
			+ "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");
		DELTA.put("XYScatter", ""
			+ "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");
		DELTA.put("Radar", ""
			+ "eNrtWF9oHEUY/2ZmN7PJ/U2560atyaXX/LkWS5AWK5H2Ij5oH1obqQj2obHSqkSFgKiIeORUVMQHXwVBRfBBofikxAfz1BcpaqQKGm21VmuCqVT8L+PM"
			+ "7Hc3e7t7ub3VBx8yl8t++83+fvOb+Wbm2xsChPGPgFaA8Y+hNA0zcLf8zkF0YXwJKMg/RiDFytshS+FTrmp+fOltKD1MgRB4mpV3QNqGzzmRFQRs0G6m"
			+ "3TzovoWVd0JaiC/46cUD+964gV6HjmW+f3Fh92uTC7vR8SXvWZw49dDeiVOsfD1MCPEVp5LjSK9iU5zb8BosJy31BAVLVmvRChoQbSPnWc25hXucRckJ"
			+ "kZzHmccpoRyh5yQUJDSvoQzSKCcfIGjI8UG/1tAVqx9b7W3T6h00BP1GQ7lVQGiuDfRQGHoeWy1pSFEKjd3qtxp62IbmkEcP/cth6AVstRXqxIF+Fwkt"
			+ "xYF+L6EMRqxNGJxsm74uhKEXNXQlCfQHDM4QjrAXnFKcEV7RE1GNMMWJyGKMsF4oq/zWD06OzbrnPtFuwqycmvNrclLb8jMKGUDXJbkW++QnA/sBwT/x"
			+ "E6XzVm3vW7/qVU4Z/xkoadT+xtdWDy0d+eXF0+j4nT/17mWYPrPrL3T8waeLl2FHZWBZL7h+5qTVlsHcN+FJITKOq1XbrZ24b2Aq2K+hUE9rB2+cGidj"
			+ "JOy1mnePQqdCVW8oysk6QxCvlCIHfye5JsLdnRxi5ORQjtVCIje2ahA26K9937veVN1KhknYa558pKMcnBc5JzBgBBXmUWEgfnBp33oKz2Lt5mqe5EjY"
			+ "205hY43T4IDZKGdTGzn5apyY7qnG964bP4u5j4EjxAlH7xDezT0OaYxeo/5+R6U9vHnA1O/Sax5g0lGOFeqt+QIcbbOrrpLmmnc0lEgoRSh0B6XY6ojV"
			+ "2GmOdt7fPCjzQaE7qIWCX2DFZqukU/LxoDa2qqBk3VZD0J7kUJ4E2s/cOhSEOOiobRZA6NKcNpOsXIE8gcMOMh2Dx+F1XTWOM+KYXoivqBWow3qxL7rR"
			+ "90xYMzgjEkOphjI4bnWCXqABKEsOtZJD7eTQni6hOmIeSAVSiFoN13Aap0liKU5yaG+SXvQ2ewECWnvRl1xKKomUVKsU4ZOSTsKX9gVI/ffxZZLwZXx8"
			+ "zZTo8WWT8GVNfyGgL5eEL+fjU1cfXz7EB9AxlBXmPgN7hFhKRb1NWPIxq7mbrT2BV2GytaTIIsWZVFR+beTrdSlkkn8W5MOfpcJiKyEP6ZCgJRWJSWV3"
			+ "pqIxqaAzFWtDRbqnsv47Vfa/pNK/BvwkzH0OBpXDS/NF9btIfu/0Y9xX2TvRDW+UjbJR/s+F4S8P5j4PPQVYTqn1LM2iMTcb0zXmgDGvMOaVxrzKmFuM"
			+ "ebUxB405ZMySMYeNudWYZWNuM+aIMUeNOWbMcWNWjLldm42sK8SfTB0afYjniIU2R2QERu1mFlcg81ZQreoszll5Am4m8Debn52fK80/WL+tfnv9rvqB"
			+ "rgN0bU21I8moJJuCObgXZmA2YbTz6kDXyqo3F33MM8CsYX2wojLIzD+5zruB");
		DELTA.put("Bubble", ""
			+ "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");
		DELTA.put("Stock", ""
			+ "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"
			+ "K64YznW24jrDuXIrrhzOdbfiuhx38f8bO5hm");
		DELTA.put("Numeric", ""
			+ "eNpjZK5hFu9gsPj//zI3AxowcUCw/4PB+3oo/Z8RKs7EwMjIcAUAdEcU1A==");
		DELTA.put("Gauge", ""
			+ "eNqtWF1sFUUUPrOzy2572+69uy0VqbZyaaG21B8wqeSq9wF9MhENmChGCfVfURNJ/HtpYiVo+mLig68+NPFBfTDGxAhJI4kSExApahVRVASBRjFagtp0"
			+ "PHN27u7enV3uQjvTdLPnzHfOmW/PzJy5DBi3vwSjD7h9CHo2wmPwEAA8C+mN21NgAP5xBgVevhraDPjGlpr7D70PoycNYAx28vIAtFhwxGaoYGABiQ1e"
			+ "7ofiEhQDLJEQITuNtevGGrWxTmIsmVlGqg5SCeGuCgIj1SAvD0GLEN/bO/aOV8Yrt69VgqMo2H3deKUyoAQ/oOCDfeOVHXt5+Ua4VogfbY427muSMchI"
			+ "VqpnMUHArZb0ZYCJapq/hCbmbymbx8hmlx3Y7ECbQDaT7TAPbCLUVtCfEAqw2SoSlENLGE69gR4d+jOF02uWlNemDK8fGxr0F/I6xtsV1M2A3qlDjxP0"
			+ "jNlDkA7iLQ36tg79laC9Zo366Nkw4BOpUCcP9CRBj9RBkU8NulZn+DeEcpyrpz5OW/65niJob0NoSsCnKeA9Zrdi2M2gKSUlzlAibqbUDRKRp0J/r/NK"
			+ "C2XGHv70u9XjPW8cJDHjpitz/g9MMgv7FdAMSnQWV3Az9Y2gwH/ap3tvaB29ef0MbRi40/wFhombyN9yjatB521nxvxiOd/wuRL8Yx/f484989mmb5Xg"
			+ "X3u26+m5gf7LjhpgMfB45zswJkSr001Rm/WT2DVVTc6rW5/q4+erq9kqpksjay9Ao6a2tSCcNqcb8rWeVPKH2JoU8SWH48bYiTO0UmPnyrh2MnhuqK5g"
			+ "VzFdGo18vmE4Ki9cJx6hIdMgiLCoIrQSuLO3XCjCY0q7tFpkLtOlWRHW1riRJMxS4XgZ4RSreb7pcDW/9ILfz+SdL4EjxCMO7RDBy6MOq7FnKNETjjws"
			+ "1cuT8Zft8ZenFBLPqxLvfA+6hFiKH+TewB3229SmaWJXX+wBHOCoTj4xpufgciGWobE18CBuPefEOfHmelxsfhj4dt75MrQLcYcj9wF5NssWqjl37gpK"
			+ "B3xZx8uD0FKCTWFu0KEeCOhLfQg3wfV0wMZHyXEI9JJALwKugwPwOgE9HegngX4EFPAi3ENAvw5IlI/BoBB30yfJ0w0oE2vvAnK0xYGMXT5HOrSSEbYY"
			+ "RozFMMIXw4i5GEashRkpqWp0xJGpCjBJjVT9pGoKVUJMToaupao5VE1MzM7u3x9TFUJVYDKmaglV8/OfYIupWmOqubnpaVItJ5UbqkZHq9hI1UkMlBQD"
			+ "/KIZoKK7BNucfbLei5bftjD2YBRWDyXyD/CWEaR2O5xqTid9N6OLQWApYmHrViHUQh5JrscSzA8ldoBAUCvrFTAaFcV+TQIYCcLDRxLEsHYOugJOOExl"
			+ "jQJOOPGLBDHrLYxZL8msR8wyqHFCzHqXwqwXy8qQIE9n1ksy66Ux6+nMeklmvTRmPZ1ZL8msl8asvzBmfSSyzokfz9lReZ1EZn3ig8PDZiNmTxghs36M"
			+ "WflfHQUj+hmSYNZPY9bXmfWTzPppzPo6s36SWT/BLJ01O+Vl4qOCi/O2wK5duj1eOEBlQ1AbFvCq3xQWGrtgWIipQlqZZ1JJoLeojIqZOFzQ62hIhQfg"
			+ "JnVIxkx8lTQBlaq6+qeaMHQTXxfSyi8r00RsIlgDvgo4eLqgD+zLgGacK1jdviYLVmlKDnRVSbklpVBHnyynT6uxT5bXp5HTJzT2aeT1yTN8sov3yfP6"
			+ "NBdvnmZjnyvUZfs/Lq/4B9WvPu2ZP2j0WeHWI0G1TUwIecbjin3lfywSxt0=");
		DELTA.put("Gantt", ""
			+ "eNpjZG5iFl/EvOP//6Xi7AwMDIxAzATEzFA2BOjBWTpwFkwVDKjgVU0p8AVCfYYUINRnqITCUQAELKNBMJIBEwMjI8M5ACc3Ch0=");
		DELTA.put("Funnel", ""
			+ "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");
	}

	/** The type's template; null for a type the SDK does not change a chart to (Histogram). */
	static byte[] template(String type) {
		byte[] base = inflate(BASE);
		if (type.equals("Bar")) return base;
		String delta = DELTA.get(type);
		if (delta == null || base == null) return null;
		byte[] d = inflate(delta);
		if (d == null) return null;
		Tf3 b = Tf3.read(base), t = Tf3.read(base);
		t.recs.clear();
		int at = 0, p = 0;
		while (p < d.length) {
			int op = d[p++];
			if (op == 5) {
				t.header = Arrays.copyOfRange(d, p, p + 256);
				p += 256;
				continue;
			}
			int v = Bytes.u16(d, p);
			p += 2;
			if (op == 1) for (int k = 0; k < v; k++) t.recs.add(b.recs.get(at++));
			else if (op == 2) at += v;
			else if (op == 3) {
				int n = Bytes.u16(d, p);
				t.recs.add(new Tf3.Rec(v, Arrays.copyOfRange(d, p + 2, p + 2 + n)));
				p += 2 + n;
			} else if (op == 4) {
				t.tail = Arrays.copyOfRange(d, p, p + v);
				p += v;
			}
		}
		return t.toBytes();
	}

	static byte[] inflate(String b64) {
		byte[] z = Base64.getDecoder().decode(b64);
		rptkit.core.Zlib.Inflated plain = rptkit.core.Zlib.inflate(z, 0, z.length);
		return plain == null ? null : plain.data;
	}
}
