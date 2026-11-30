const serverStages = {
  pickup: 'pickup', received: 'received', wash: 'wash', dry: 'drying',
  ready: 'ready', pack: 'ready', warehouse: 'warehouse', delivery: 'delivery',
  debt: 'debt', done: 'completed', cancelled: 'cancelled',
};

const appStages = {
  pickup: 'pickup', received: 'received', wash: 'wash', drying: 'dry',
  ready: 'ready', warehouse: 'warehouse', delivery: 'delivery',
  debt: 'debt', completed: 'done', cancelled: 'cancelled',
};

const columns = 'id,address,phone,status,paid_amount,created_at,app_data,revision';
const pageSize = 500;

function fromRow(row) {
  const data = row.app_data ?? {};
  return {
    ...data,
    id: row.id,
    address: row.address ?? '',
    phone: row.phone ?? '',
    stage: row.status === 'ready' && data.stage === 'pack' ? 'pack' : appStages[row.status],
    paid: Number(row.paid_amount ?? 0),
    createdAt: Date.parse(row.created_at) || 0,
    revision: row.revision,
    items: Array.isArray(data.items) ? data.items : [],
  };
}

function toRow(order) {
  const { id, revision, address, phone, paid, createdAt, ...data } = order;
  if (!Object.hasOwn(serverStages, data.stage)) throw new Error('Buyurtma bosqichi noma’lum');
  return {
    address,
    phone: phone || null,
    status: serverStages[data.stage],
    paid_amount: paid ?? 0,
    app_data: data,
  };
}

export function createOrderRepository(db, companyId) {
  if (!companyId) throw new Error('Ishxona tanlanmagan');

  return {
    async list() {
      const orders = [];
      let after;
      do {
        let request = db.from('orders').select(columns).eq('company_id', companyId)
          .order('id').limit(pageSize);
        if (after) request = request.gt('id', after);
        const { data, error } = await request;
        if (error) throw error;
        orders.push(...data.map(fromRow));
        after = data.length === pageSize ? data[data.length - 1].id : undefined;
      } while (after);
      return orders.sort((a, b) => b.createdAt - a.createdAt);
    },

    async create(order) {
      if (order.stage !== 'pickup') throw new Error('Yangi buyurtma Olish kerak bo‘limidan boshlanadi');
      const { data, error } = await db.from('orders')
        .insert({ ...toRow(order), id: order.id, company_id: companyId })
        .select(columns).single();
      if (error) throw error;
      return fromRow(data);
    },

    async update(order) {
      if (!Number.isSafeInteger(order.revision)) throw new Error('Buyurtmani serverdan qayta yuklang');
      const { data, error } = await db.from('orders').update(toRow(order))
        .eq('company_id', companyId).eq('id', order.id).eq('revision', order.revision)
        .select(columns).maybeSingle();
      if (error) throw error;
      if (!data) throw new Error('Buyurtma o‘zgargan yoki unga ruxsatingiz yo‘q. Ro‘yxatni yangilang.');
      return fromRow(data);
    },
  };
}
