export interface MachineCommand { seconds: number; speed: number; temperature: string; reverse: boolean; }
export interface EditorPart { text?: string; command?: MachineCommand; preserved?: string; }
export interface EditorStep { parts: EditorPart[]; }
export interface EditorIngredient { amount: string; unit: string; name: string; }
export interface EditorSection { name: string; ingredients: EditorIngredient[]; steps: EditorStep[]; }
export interface RecipeDraft {
  version: string;
  edited: boolean;
  sourceChanged: boolean;
  name: string;
  recipeYield: string;
  sections: EditorSection[];
  warnings: string[];
  preview: any;
}
