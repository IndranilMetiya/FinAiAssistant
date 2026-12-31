// The example on the home page. Every payment in it is made up.
{
  const messages = [
    { store: 'Green Grocers', amount: 640, kind: 'Groceries', text: 'Rs.640.00 debited from A/c XX1234 to GREEN GROCERS. UPI Ref 6345…' },
    { store: 'Corner Cafe', amount: 280, kind: 'Food', text: 'INR 280.00 spent on Card XX5678 at CORNER CAFE.' },
    { store: 'City Metro', amount: 150, kind: 'Transport', text: 'Rs.150.00 paid from A/c XX1234 to CITY METRO.' },
  ];
  const colours = { Groceries: '#087c65', Food: '#f0a22e', Transport: '#3f7fb5' };
  const start = { Groceries: 1240, Food: 560, Transport: 300 };
  const earlier = [{ store: 'Fresh Mart', amount: 1240 }, { store: 'Lunch Box', amount: 560 }, { store: 'Auto ride', amount: 300 }];
  const $ = id => document.getElementById(id);
  const rupees = value => '₹' + value.toLocaleString('en-IN');
  const make = (tag, text, name) => { const e = document.createElement(tag); if (text) e.textContent = text; if (name) e.className = name; return e; };
  let read = [], approved = [];

  const draw = () => {
    $('sms').replaceChildren(...messages.map(m => {
      const button = make('button'), done = read.includes(m);
      button.type = 'button';
      button.disabled = done;
      button.append(make('b', done ? 'Added to Spenyo' : 'Your bank'), m.text);
      button.onclick = () => { read.push(m); draw(); $('say').textContent = `${m.store}, ${rupees(m.amount)}, is waiting for review.`; $('review').querySelector('button')?.focus({ preventScroll: true }); $('phone').scrollIntoView({ block: 'nearest' }); };
      return button;
    }));
    const sums = { ...start };
    approved.forEach(m => sums[m.kind] += m.amount);
    const total = Object.values(sums).reduce((a, b) => a + b), top = Math.max(...Object.values(sums));
    $('total').textContent = rupees(total);
    Object.entries(sums).forEach(([kind, sum]) => {
      let row = $('bar-' + kind);
      if (!row) {
        row = make('div', '', 'bar');
        row.id = 'bar-' + kind;
        row.append(make('span', kind), make('strong'), make('i'));
        row.style.setProperty('--c', colours[kind]);
        $('bars').append(row);
      }
      row.children[1].textContent = rupees(sum);
      row.style.setProperty('--w', sum / top * 100 + '%');
    });
    const next = read.find(m => !approved.includes(m));
    const card = make('div', '', 'card');
    if (next) {
      card.classList.add('review');
      const pay = make('div', '', 'pay'), button = make('button', 'Approve');
      pay.append(make('div', next.store), make('div', '−' + rupees(next.amount)));
      button.type = 'button';
      button.onclick = () => { approved.push(next); draw(); $('say').textContent = `Approved. Spent this month: ${$('total').textContent}.`; };
      card.append(pay, make('span', `${next.kind} · from SMS`), button);
    } else {
      card.append(make('strong', approved.length === messages.length ? 'You’re all caught up' : 'Nothing to review'), make('br'), make('span', approved.length === messages.length ? 'Your spending is up to date.' : 'Tap a bank SMS to add it.'));
    }
    $('review').replaceChildren(card);
    $('recent').replaceChildren(...[...approved].reverse().concat(earlier).slice(0, 3).map(m => {
      const row = make('div', '', 'row');
      row.append(make('span', m.store), make('div', '−' + rupees(m.amount)));
      return row;
    }));
    $('again').hidden = !read.length;
  };
  $('again').onclick = () => { read = []; approved = []; draw(); };
  draw();
}
