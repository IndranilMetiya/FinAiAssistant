export type TransactionTimeSource =
  | "BANK_REPORTED"
  | "EMAIL_RECEIVED"
  | "DATE_ONLY"
  | "USER_ENTERED"
  | "UNKNOWN";

const IST = "Asia/Kolkata";


function parseTransactionDate(
  raw: string | null | undefined
): Date | null {

  if (!raw) return null;

  let value = raw.trim();


  // Handle date-only values.

  if (/^\d{4}-\d{2}-\d{2}$/.test(value)) {

    value += "T00:00:00+05:30";

  } else if (
    /^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?$/
      .test(value)
  ) {

    // The confirmed ledger stores LocalDateTime in IST.

    value = value.replace(" ", "T") + "+05:30";
  }


  // Handle Java timestamp precision.

  value = value.replace(/(\.\d{3})\d+/, "$1");

  const date = new Date(value);

  return Number.isNaN(date.getTime()) ? null : date;
}


export function describeTransactionTime(
  raw: string | null | undefined,
  source?: TransactionTimeSource | null
): { label: string; detail: string } {

  const date = parseTransactionDate(raw);

  if (!date) {

    return {
      label: "Unknown date",
      detail: "Time unavailable"
    };
  }


  const day = new Intl.DateTimeFormat("en-IN", {

    timeZone: IST,
    day: "numeric",
    month: "short",
    year: "numeric",

  }).format(date);


  const time = new Intl.DateTimeFormat("en-IN", {

    timeZone: IST,
    hour: "numeric",
    minute: "2-digit",
    hour12: true,

  }).format(date);


  const clock = new Intl.DateTimeFormat("en-GB", {

    timeZone: IST,
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",

  }).format(date);


  switch (source) {

    case "BANK_REPORTED":

      return {
        label: `${day}, ${time}`,
        detail: "Bank-reported time"
      };


    case "EMAIL_RECEIVED":

      return {
        label: `${day}, ~${time}`,
        detail: "Time the alert arrived · estimated"
      };


    case "DATE_ONLY":

      return {
        label: day,
        detail: "Time unavailable"
      };


    case "USER_ENTERED":

      return {
        label: `${day}, ${time}`,
        detail: "Manually entered time"
      };


    default:

      return {

        label: clock === "00:00:00"
          ? day
          : `${day}, ${time}`,

        detail: "Time unverified"
      };
  }
}


export default function TransactionTime({

  date,
  source,
  inline = false

}: {

  date: string | null | undefined;

  source?: TransactionTimeSource | null;

  inline?: boolean;

}) {

  const { label, detail } =
    describeTransactionTime(date, source);


  if (inline) {

    return (
      <span>
        {label}{" "}
        <span className="muted">
          · {detail}
        </span>
      </span>
    );
  }


  return (

    <span className="block">

      <span className="block">
        {label}
      </span>

      <small className="block muted">
        {detail}
      </small>

    </span>

  );
}