# Shopping checklist · M3

[Open the editable frames](https://www.figma.com/design/WPmz3r0efh7jF2BQmUTfRt/M3?node-id=1359-26392) · [Try the prototype](https://www.figma.com/proto/WPmz3r0efh7jF2BQmUTfRt/M3?page-id=0%3A1&node-id=1359-26393&starting-point-node-id=1359%3A26393) · [Design issue #768](https://github.com/Commando-swent/Commando/issues/768)

The shopper needs to know what is left at the current store and which items must wait for a reply. The internal F7 pilot also surfaced a misleading empty state. An accepted order can be absent from the list while its payment is unconfirmed.

![Two shopping states followed by the English and French empty states](shopping-checklist-m3.png)

## Walk through the prototype

Start on [Shopping in progress](https://www.figma.com/design/WPmz3r0efh7jF2BQmUTfRt/M3?node-id=1359-26393). Tap **Whole milk** to open [Milk purchased](https://www.figma.com/design/WPmz3r0efh7jF2BQmUTfRt/M3?node-id=1359-26400), then tap it again to undo. This is the only interactive product in the prototype.

| What to check | Before checking milk | After checking milk |
| --- | --- | --- |
| Products bought | 2 of 5 (40%) | 3 of 5 (60%) |
| Migros | 1 of 3 | 2 of 3 |
| Coop | 1 of 2 | 1 of 2 |
| Confirmed paid total | CHF 24.60 | CHF 24.60 |

The milk badge shows two units. Buying both completes one product. Penne stays partially purchased because only one of three units is in the basket. A check mark and a struck-through label distinguish completed products even without color. The amber panel keeps the pending soy drink separate from the five products the shopper can buy.

## Empty list

Compare the [previous empty state](https://www.figma.com/design/WPmz3r0efh7jF2BQmUTfRt/M3?node-id=809-7272) with the [English](https://www.figma.com/design/WPmz3r0efh7jF2BQmUTfRt/M3?node-id=1359-26407) and [French](https://www.figma.com/design/WPmz3r0efh7jF2BQmUTfRt/M3?node-id=1359-26420) frames. Both explain when products appear and offer Refresh. Neither assumes that an order exists or that payment has failed. These two frames illustrate the copy and layout. Refresh does not simulate a payment.

## Visual references

The [previous multi-store frame](https://www.figma.com/design/WPmz3r0efh7jF2BQmUTfRt/M3?node-id=1250-24640) provides the baseline for the store sections. The revised header reuses the Home grocery bag, Plus Jakarta Sans and the app's green palette. The progress bar and store counts update together so the shopper can check the current store at a glance.
